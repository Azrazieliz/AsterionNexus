package com.asterion.nexus

import android.content.Context
import com.azrael.galleryflow.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Duration
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipFile
import com.asterion.nexus.NexusDownloadV11Contract.Adapter
import com.asterion.nexus.NexusDownloadV11Contract.Source
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Work
import com.asterion.nexus.NexusDownloadV11Contract.Scope
import com.asterion.nexus.NexusDownloadV11Contract.Page
import com.asterion.nexus.NexusDownloadV11Contract.Output

/** Public/authorized publisher acquisition method, not another queue. All
 * retained work/member identities go to the common acquisition agent. No
 * transmission to a storage account occurs here. */
internal object NexusDownloadV11Web : Adapter {
    private val videoModules=setOf("Porn","Hentai")
    private val methods=setOf("adaptive","web","gallery","video","legacy-gallery")
    private val clean=Regex("""[\\/:*?"<>|\p{Cntrl}]""")
    private val mediaTypes=setOf("ImageObject","VideoObject","AudioObject","MediaObject","DigitalDocument")
    private val excludedSelector="header,nav,footer,aside,.related,.recommendations,.recommended,.advertisement,.ads,[data-ad],.carousel"
    private val mediaSelector="a[download],a[rel~=original],[data-original-url],[data-download-url],[data-file-url],video[src],video source[src],audio[src],audio source[src],track[src],[itemprop=contentUrl]"
    private val extentPattern=Regex("^[a-fA-F0-9]{64}$")
    private val subtitleTypes=setOf("text/vtt","application/x-subrip")
    private val manifestMime="application/vnd.apple.mpegurl"
    private val dashMime="application/dash+xml"
    private fun manifest(mime:String)=mime==manifestMime||mime==dashMime

    override fun supports(source:Source)=source.module!="Torrents"&&
        source.method in methods&&AdaptiveProviderUrl.parse(source.url)!=null

    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Acquisition paused")}
    private fun meta(source:Source)=JSONObject(source.metadata)
    private fun registeredEntry(source:Source):String {
        val entry=opt(meta(source),"entryUrl") ?: return source.url
        return stable(source.url,entry)?.takeIf{samePublisher(source.url,it)}
            ?:throw IOException("Registered catalogue entry is outside the verified publisher")
    }
    private fun recipe(source:Source)=meta(source).optJSONObject("catalogue")?:JSONObject()
    private fun digest(raw:String)=NexusOriginalStore.sourceKey(raw)
    private fun opt(row:JSONObject,key:String)=row.opt(key)?.takeIf{it!=JSONObject.NULL&&it !is JSONObject&&it !is JSONArray}
        ?.toString()?.trim()?.takeUnless{it.isBlank()||it=="null"}
    private fun safe(url:String)=GalleryListing.retainable(url)
    private fun samePublisher(root:String,url:String)=AdaptiveProviderUrl.samePublisher(root,url)
    private fun stable(root:String,raw:String?):String?=raw?.let{AdaptiveProviderUrl.resolve(root,it)}?.takeIf(::safe)
    private fun pathLeaf(address:String)=runCatching{URI(address).path.substringAfterLast('/')}.getOrDefault("")
    private fun filename(title:String,id:String,extension:String)=
        title.replace(clean,"_").trim().trim('.').take(100).ifBlank{"Original"}+"-"+id.take(12)+"."+extension
    private fun strings(value:Any?):List<String> = when(value){
        is JSONArray->(0 until value.length()).flatMap{strings(value.opt(it))}
        is String->value.split(',').map(String::trim).filter(String::isNotBlank)
        else->emptyList()
    }
    private fun types(row:JSONObject)=strings(row.opt("@type")).map{it.substringAfterLast('/').substringAfterLast('#')}.toSet()
    private fun objects(value:Any?):List<JSONObject> = when(value){
        is JSONArray->(0 until value.length()).flatMap{objects(value.opt(it))}
        is JSONObject->listOf(value)
        else->emptyList()
    }
    /** Keep only directly declared JSON-LD entities and graph entries. A
     * recommendation's nested media must never become selected originals. */
    private fun structured(page:Document):List<JSONObject> = page.select("script[type=application/ld+json]").flatMap{script->
        val raw=script.data().ifBlank{script.html()}.trim()
        val decoded=runCatching{if(raw.startsWith("["))JSONArray(raw) else JSONObject(raw)}.getOrNull()
        objects(decoded).flatMap{root->listOf(root)+objects(root.opt("@graph"))}
    }
    private fun subject(row:JSONObject):String?=opt(row,"url")?:opt(row,"@id")
    /** An explicit structured next-page relation is another form of
     * observed publisher navigation. No endpoint, cursor value or URL
     * template is invented. Conflicting DOM or structured next links
     * leave coverage unresolved. */
    private fun typedNextDeclarations(doc:Document):List<String>{
        val selected=NexusDownloadV11CatalogueEvidence.observe(doc).navigationEntities
        return selected.flatMap{row->
            val raw=row.opt("nextPage")
            when(raw){
                is String->listOf(raw)
                is JSONObject->listOfNotNull(subject(raw))
                is JSONArray->(0 until raw.length()).mapNotNull{index->
                    when(val item=raw.opt(index)){is String->item;is JSONObject->subject(item);else->null}
                }
                else->emptyList()
            }
        }
    }
    internal fun structuredNext(doc:Document,publisher:String,
                                sibling:(String,String)->Boolean={a,b->AdaptiveProviderEngine.paginationSibling(a,b)}):AdaptiveProviderEngine.Continuation?{
        val declarations=typedNextDeclarations(doc)
        if(declarations.isEmpty())return null
        val links=declarations.map{stable(doc.location(),it)}
        val selectedNext=links.distinct().singleOrNull()
        if(selectedNext==null||!samePublisher(publisher,selectedNext)||!sibling(doc.location(),selectedNext))
            return AdaptiveProviderEngine.Continuation(blocked=true)
        val explicitControls=doc.select("a[rel~=next],link[rel~=next],[data-next-url]").filter{
            it.closest(excludedSelector+",[hidden],[disabled],[aria-disabled=true]")==null
        }.mapNotNull{control->
            control.attr("data-next-url").ifBlank{control.attr("href")}.takeIf(String::isNotBlank)?.let{stable(doc.location(),it)}
        }.distinct()
        if(explicitControls.any{!AdaptiveProviderUrl.sameSelection(selectedNext,it)})return AdaptiveProviderEngine.Continuation(blocked=true)
        return AdaptiveProviderEngine.Continuation(selectedNext)
    }
    /** A custom key is considered only for a precise publisher declaration
     * on this actual selected page; ordinary labels, templates, bare cursor
     * tokens and unrelated cards never introduce custom pagination scope. */
    private fun explicitlyObservedNext(doc:Document):String?{
        fun visible(e:Element)=e.closest("aside,.related,.recommended,.recommendations,.preview,.trailer,.ads,.advertisement,[data-ad],.carousel,.slider,[hidden],[disabled],[aria-disabled=true],.disabled")==null
        val controls=doc.select("a[rel],link[rel]").filter{visible(it)&&it.attr("rel").split(Regex("\\s+")).any{role->role.equals("next",true)}}
        val cursorControls=doc.select("button[data-next-url],a[data-next-url],[role=button][data-next-url]").filter{control->
            visible(control)&&(control.attr("data-next-cursor").isNotBlank()||control.attr("data-has-more").lowercase() in setOf("true","1"))
        }
        val authority=controls.flatMap{c->listOf(c.attr("href"),c.attr("data-next-url")).filter(String::isNotBlank)}+
            cursorControls.map{it.attr("data-next-url")}.filter(String::isNotBlank)+typedNextDeclarations(doc)
        if(authority.isEmpty())return null
        // Other actual pager declarations must not contradict a newly
        // learned unknown successor, even when they have no rel attribute.
        val raw=authority+doc.select("[data-next-url]").filter(::visible).map{it.attr("data-next-url")}.filter(String::isNotBlank)
        return raw.map{stable(doc.location(),it)}.distinct().singleOrNull()
    }
    private fun observedContinuation(doc:Document,source:Source,catalogue:Boolean,
                                     pagination:NexusDownloadV11CataloguePagination?=null):AdaptiveProviderEngine.Continuation{
        val declared=if(pagination!=null)explicitlyObservedNext(doc)else null
        val sibling:(String,String)->Boolean={here,target->
            if(pagination==null)AdaptiveProviderEngine.paginationSibling(here,target)
            else pagination.knownSuccessor(here,target)||
                declared!=null&&AdaptiveProviderUrl.sameSelection(declared,target)&&pagination.observedKey(here,target)!=null
        }
        val native=AdaptiveProviderEngine.continuation(doc,catalogue,{samePublisher(source.url,it)},sibling=sibling)
        val structured=structuredNext(doc,source.url,sibling)?:return native
        if(structured.blocked||native.explicitEnd||native.address!=null&&!AdaptiveProviderUrl.sameSelection(native.address,structured.address))
            return AdaptiveProviderEngine.Continuation(blocked=true)
        return structured
    }
    private fun improvePagination(context:Context,source:Source,doc:Document,r:JSONObject,catalogue:Boolean,stop:()->Boolean,
                                  pagination:NexusDownloadV11CataloguePagination?=null):Document{
        val original=observedContinuation(doc,source,catalogue,pagination)
        if(!original.blocked)return doc
        val initial=if(catalogue)cards(doc,source,r).map{it.url}.toSet()
            else selectedMembers(doc,source,r).map{it.key}.toSet()
        if(initial.isEmpty())return doc
        val rendered=try{
            NexusDownloadV11Rendered.page(context,source.url,doc.location(),stop){fresh->
                val observed=if(catalogue)cards(fresh,source,r).map{it.url}.toSet()
                    else selectedMembers(fresh,source,r).map{it.key}.toSet()
                observed.containsAll(initial)
            }
        }catch(e:Exception){active(stop);null}?:return doc
        val improved=observedContinuation(rendered,source,catalogue,pagination)
        // Do not discard any positively observed original or card while
        // resolving a browser-generated next control.
        return if(!improved.blocked&&improved.address!=null)rendered else doc
    }
    private fun memberContinuation(doc:Document,source:Source,r:JSONObject,pagination:NexusDownloadV11CataloguePagination):AdaptiveProviderEngine.Continuation{
        val actual=observedContinuation(doc,source,false,pagination)
        val selector=opt(r,"memberNextSelector")?:return actual
        val controls=doc.select(selector).filter{it.closest("[hidden],[disabled],[aria-disabled=true],.disabled")==null}
        val links=controls.map{stable(doc.location(),it.attr("href"))}
        if(links.isEmpty())return actual
        val address=links.distinct().singleOrNull()?:return AdaptiveProviderEngine.Continuation(blocked=true)
        val explicit=explicitlyObservedNext(doc)
        val admissible=pagination.knownSuccessor(doc.location(),address)||
            explicit!=null&&AdaptiveProviderUrl.sameSelection(explicit,address)&&pagination.observedKey(doc.location(),address)!=null
        if(!admissible||actual.explicitEnd||actual.address!=null&&!AdaptiveProviderUrl.sameSelection(actual.address,address))
            return AdaptiveProviderEngine.Continuation(blocked=true)
        val declaredLinks=doc.select("a[rel~=next],link[rel~=next],[data-next-url]").filter{
            it.closest(excludedSelector+",[hidden],[disabled],[aria-disabled=true],.disabled")==null
        }.flatMap{control->listOf(control.attr("href"),control.attr("data-next-url")).filter(String::isNotBlank)}+
            typedNextDeclarations(doc)
        if(declaredLinks.any{raw->stable(doc.location(),raw)?.let{AdaptiveProviderUrl.sameSelection(it,address)}!=true}||
            actual.blocked&&explicit!=null&&!AdaptiveProviderUrl.sameSelection(explicit,address))
            return AdaptiveProviderEngine.Continuation(blocked=true)
        // The entry's actual positive selector remains useful, but cannot
        // invent a custom cursor, override a disagreeing Next, or turn a
        // missing selector into a terminal inventory.
        return AdaptiveProviderEngine.Continuation(address)
    }
    private fun tagged(row:JSONObject,key:String):String?=opt(row,key)?:objects(row.opt(key)).firstNotNullOfOrNull{opt(it,"name")}
    private fun duration(row:JSONObject):Double?=opt(row,"duration")?.let{raw->
        raw.toDoubleOrNull()?.takeIf{it>0&&it.isFinite()}?:runCatching{Duration.parse(raw).toMillis()/1000.0}.getOrNull()?.takeIf{it>0}
    }
    private fun mime(address:String,hint:String?=null):String?{
        val ext=pathLeaf(address).substringAfterLast('.',"").lowercase(Locale.ROOT)
        val byUrl=when(ext){
            "jpg","jpeg"->"image/jpeg";"png"->"image/png";"gif"->"image/gif";"webp"->"image/webp";"avif"->"image/avif"
            "mp4","m4v"->"video/mp4";"mov"->"video/quicktime";"webm"->"video/webm";"mkv"->"video/x-matroska"
            "flv"->"video/x-flv";"ts"->"video/mp2t";"m3u8"->manifestMime;"mpd"->dashMime
            "zip"->"application/zip";"rar"->"application/x-rar-compressed";"7z"->"application/x-7z-compressed"
            "vtt"->"text/vtt";"srt"->"application/x-subrip";"txt"->"text/plain"
            else->AdaptiveFileFormat.entries.firstOrNull{it.extension==ext}?.mime
        }
        val declared=hint?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)?.let{if(it in setOf("application/x-mpegurl","audio/mpegurl","audio/x-mpegurl"))manifestMime else it}?.takeIf{
            it.startsWith("image/")||it.startsWith("video/")||it in subtitleTypes||manifest(it)||
                AdaptiveFileFormat.fromMime(it)!=null||it=="text/plain"&&(byUrl==null||byUrl=="text/plain")||it in setOf("application/zip","application/x-rar-compressed","application/x-7z-compressed")
        }
        if(declared!=null&&byUrl!=null&&declared.substringBefore('/')!=byUrl.substringBefore('/'))return null
        return declared?:byUrl
    }
    private fun extension(mime:String,address:String)=when(mime){
        "image/jpeg"->"jpg";"video/mp4"->"mp4";"video/quicktime"->"mov";"video/x-matroska"->"mkv"
        "video/x-flv"->"flv";"video/mp2t"->"ts";manifestMime,dashMime->"mp4";"application/zip"->"zip"
        "application/x-rar-compressed"->"rar";"application/x-7z-compressed"->"7z";"application/x-archive"->"archive";"text/vtt"->"vtt";"application/x-subrip"->"srt";"text/plain"->"txt"
        else->NexusDownloadV11WrittenProse.extension(mime)?:AdaptiveFileFormat.fromMime(mime)?.extension?:pathLeaf(address).substringAfterLast('.',"").lowercase(Locale.ROOT).takeIf{it.matches(Regex("[a-z0-9]{1,12}"))}
            ?:mime.substringAfter('/').takeIf{it.matches(Regex("[a-z0-9]{1,12}"))}?:"bin"
    }
    private fun kind(mime:String)=when{
        mime.startsWith("image/")->MediaKind.IMAGE
        mime.startsWith("video/")->MediaKind.VIDEO
        mime in setOf("application/zip","application/x-rar-compressed","application/x-7z-compressed","application/x-archive")->MediaKind.ARCHIVE
        else->MediaKind.FILE
    }
    private fun transport(context:Context,source:Source,stop:()->Boolean,allowRetiredOriginal:(String)->Boolean={false})=
        AdaptiveProviderTransport(context,source.url,{!stop()&&!Thread.currentThread().isInterrupted},readOnlyCatalogue=true,
            allowRetiredOriginal=allowRetiredOriginal)
    private fun retiredSelection(context:Context,source:Source,work:Work,member:Member):(String)->Boolean=
        {address->
            AdaptiveProviderUrl.sameProvider(source.url,address)&&
                !SiteSession.explicitlyDisconnected(context,source.url)&&
                NexusDownloadV11Store(context).use{store->
                    val live=store.source(source.id,source.module)
                    live!=null&&(store.selectedOriginal(work,member)||
                        live.enabled&&!meta(live).optBoolean("transient")&&meta(live).optBoolean("ownerRegistered"))
                }
        }
    private fun page(context:Context,source:Source,address:String,stop:()->Boolean,
                     ready:((Document)->Boolean)?=null):Document=page(context,source,address,stop,ready,null)

    private fun page(context:Context,source:Source,address:String,stop:()->Boolean,
                     ready:((Document)->Boolean)?,oversized:((File,String?,String)->Nothing)?):Document{
        active(stop)
        require(samePublisher(source.url,address)&&safe(address)){"Catalogue continuation is outside the registered website"}
        if(SiteSession.explicitlyDisconnected(context,source.url))throw IOException("Website session has been disconnected")
        val static=try{transport(context,source,stop).pageWithOversized(address,oversized)}
        catch(e:Exception){
            active(stop)
            if(e is NexusDownloadV11LargeCatalogue.Captured||e is HttpStatusException&&e.code==429)throw e
            // Observe an already connected owner session or an isolated
            // anonymous WebView profile. No clicks, login action or challenge
            // solving; access failures never become empty successful listings.
            val rendered=NexusDownloadV11Rendered.page(context,source.url,address,stop,ready?:NexusDownloadV11Rendered::positiveEvidence)
            if(rendered==null)throw e
            return rendered
        }
        require(AdaptiveProviderUrl.sameSelection(address,static.location())){"Publisher did not return this catalogue or work"}
        if(NexusDownloadV11BrowserBlob.hasDeclaration(static)){
            val exact=NexusDownloadV11BrowserBlob.observe(static).map{it.spec}.toSet()
            val normal=selectedMembers(static,source,recipe(source)).map{it.key}.toSet()
            if(exact.isNotEmpty()){
                val live=try{NexusDownloadV11Rendered.page(context,source.url,address,stop){doc->
                    NexusDownloadV11BrowserBlob.observe(doc).map{it.spec}.toSet().containsAll(exact)&&
                        selectedMembers(doc,source,recipe(source)).map{it.key}.toSet().containsAll(normal)
                }}catch(e:Exception){active(stop);null}
                if(live!=null)return live
            }
        }
        if(ready!=null&&!ready(static)){
            val rendered=try{NexusDownloadV11Rendered.page(context,source.url,address,stop,ready)}
            catch(e:Exception){active(stop);throw e}
            if(rendered!=null)return rendered
        }
        return static
    }
    /** The Written specialist uses the same actual authorized page route,
     * scope verification, pacing and connected-browser fallback as other
     * media. This is not a new account/session or provider worker. */
    internal fun writtenPage(c:Context,source:Source,address:String,stop:()->Boolean,
                             ready:(Document)->Boolean)=page(c,source,address,stop,ready)
    internal fun writtenContinuation(doc:Document,source:Source)=observedContinuation(doc,source,false)
    /** An illustrated reader roster needs actual publisher HTML containing
     * exact page identities, not the generic rendered catalogue projection. */
    internal fun illustratedChapter(c:Context,source:Source,address:String,stop:()->Boolean):Document{
        active(stop)
        require(samePublisher(source.url,address)&&safe(address)&&!SiteSession.explicitlyDisconnected(c,source.url))
        return transport(c,source,stop).page(address).also{doc->
            require(AdaptiveProviderUrl.sameSelection(address,doc.location())){"Publisher returned another illustrated chapter"}
            active(stop)
        }
    }
    internal fun fullWrittenChapter(c:Context,source:Source,address:String,stop:()->Boolean,allowPage:Boolean=false):Document{
        active(stop)
        require(samePublisher(source.url,address)&&safe(address)&&!SiteSession.explicitlyDisconnected(c,source.url))
        // Prefer the complete ordinary publisher HTML. A catalogue
        // projection is never enough for a chapter. If the selected
        // reader is a script shell or positively reports unfinished
        // loading, the already-connected read-only browser may provide
        // the actual ordered reader body with scoped completeness proof.
        var staticFailure:Exception?=null
        val static=try{transport(c,source,stop).page(address)}catch(e:Exception){
            active(stop);if(e is HttpStatusException&&e.code==429)throw e
            staticFailure=e;null
        }
        if(static!=null){
            require(AdaptiveProviderUrl.sameSelection(address,static.location())){"Publisher returned another chapter"}
            if(!NexusDownloadV11WrittenChapter.staticNeedsRendered(static,stop,allowPage)){active(stop);return static}
        }
        val rendered=NexusDownloadV11Rendered.writtenChapter(c,source.url,address,stop,allowPage){doc->
            AdaptiveProviderUrl.sameSelection(address,doc.location())&&NexusDownloadV11WrittenChapter.renderedReady(doc,stop,allowPage)
        }?:throw (staticFailure?:IOException("Selected chapter requires positively complete connected reader evidence"))
        require(NexusDownloadV11Rendered.liveWrittenEvidence(rendered)&&AdaptiveProviderUrl.sameSelection(address,rendered.location()))
        active(stop);return rendered
    }
    internal fun publisherCataloguePage(c:Context,source:Source,address:String,stop:()->Boolean,
                                        ready:(Document)->Boolean)=page(c,source,address,stop,ready)
    internal fun publisherCatalogueContinuation(doc:Document,source:Source,pagination:NexusDownloadV11CataloguePagination?=null)=
        observedContinuation(doc,source,true,pagination)
    // A weak unchanged static shell should not trigger a second browser
    // observation on every wake. This is only a temporary negative hint,
    // never an admission, a permanent skip or a completion witness.
    private val catalogueRechecks=object:LinkedHashMap<String,Long>(64,0.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Long>?)=size>256
    }
    private fun mayRecheck(signature:String):Boolean=synchronized(catalogueRechecks){
        val now=android.os.SystemClock.elapsedRealtime()
        val prior=catalogueRechecks[signature]
        if(prior!=null&&now-prior in 0 until 300_000L)false
        else{catalogueRechecks[signature]=now;true}
    }

    private data class Card(val url:String,val title:String,val id:String?=null,val cover:String?=null)
    private fun cards(doc:Document,source:Source,r:JSONObject):List<Card>{
        val seen=linkedMapOf<String,Card>()
        fun add(url:String?,title:String?,id:String?=null,cover:String?=null){
            if(url==null||'#' in url)return
            val exact=stable(doc.location(),url)?.takeIf{samePublisher(source.url,it)&&it!=doc.location()}?:return
            val row=Card(exact,title?.trim()?.takeIf(String::isNotBlank)?:pathLeaf(exact),id?.takeIf(String::isNotBlank),stable(doc.location(),cover))
            val old=seen[exact];if(old==null||old.title.isBlank())seen[exact]=row
        }
        for(row in NexusDownloadV11CatalogueEvidence.observe(doc).rows)
            add(subject(row),opt(row,"name"),opt(row,"identifier"),opt(row,"thumbnailUrl"))
        val selector=opt(r,"entrySelector")?:"a[rel~=bookmark],a[itemprop=url],article a[itemprop=mainEntityOfPage]"
        for(element in doc.select(selector)){
            if(element.closest(excludedSelector)!=null)continue
            val anchor=if(element.hasAttr("href"))element else element.selectFirst("a[href]")?:continue
            val id=opt(r,"workIdAttribute")?.let{element.attr(it).ifBlank{anchor.attr(it)}}
            add(anchor.attr("href"),anchor.attr("title").ifBlank{anchor.text()},id,element.selectFirst("img[src]")?.attr("src"))
        }
        return seen.values.toList()
    }
    private fun declaredCatalogueCounts(doc:Document)=NexusDownloadV11CatalogueEvidence.observe(doc).counts

    private data class Supplement(val catalog:AdaptiveCatalog?,val unresolved:Boolean)
    private fun supplement(context:Context,source:Source,address:String,root:String,doc:Document,
                           found:List<Card>,recipes:NexusDownloadV11RecipeMemory.Session,
                           total:Long?,observedCount:Long,observedBefore:(String)->Boolean,initial:AdaptiveProviderEngine.Continuation,
                           stop:()->Boolean,pagination:NexusDownloadV11CataloguePagination):Supplement?{
        val saved=recipes.candidates().filter{it.listingSelector!=null}
        if(saved.isEmpty())return null
        val transport=transport(context,source,stop)
        val staticEngine=AdaptiveProviderEngine(transport,null,{samePublisher(source.url,it)})
        val generic=found.map{it.url}.toSet()
        val known=staticEngine.observedListing(doc,saved)
        val observed=Math.addExact(observedCount,generic.map(::digest).distinct().count{!observedBefore(it)}.toLong())
        val missingRoute=known.isEmpty()&&(total==null||observed<total)
        if(!missingRoute&&!NexusDownloadV11CatalogueCoverage.needsSupplement(generic,known,total,observed,initial))return null
        // Reuse the fetched page. Let the learned selector establish a
        // supplemental roster on that exact page, not a fresh default URL.
        var selected=doc
        val signature=digest(listOf(source.module,source.id,root,address,saved.toString(),generic.sorted().toString(),
            known.sorted().toString(),initial.toString(),total.toString()).joinToString("\n"))
        if(generic.containsAll(known)&&(missingRoute||initial.address==null)&&mayRecheck(signature)){
            val rendered=try{
                NexusDownloadV11Rendered.page(context,source.url,address,stop){fresh->
                    val freshLearned=staticEngine.observedListing(fresh,saved)
                    !generic.containsAll(freshLearned)
                }
            }catch(e:Exception){active(stop);null}
            if(rendered!=null){
                selected=rendered
                synchronized(catalogueRechecks){catalogueRechecks.remove(signature)}
            }
        }
        // In particular do not expend verification on the same generic
        // cards again when the verified route has contributed nothing.
        val expected=staticEngine.observedListing(selected,saved)-generic
        if(expected.isEmpty())return null
        // Prefer the verified selectors which actually observe missing
        // rows. A stale narrow recipe must not win just because it can
        // still resolve the one generic bookmark.
        val useful=saved.sortedByDescending{(staticEngine.observedListing(selected,listOf(it))-generic).size}
        val evidence=object:AdaptiveEvidence by transport{
            override fun page(url:String)=if(AdaptiveProviderUrl.sameSelection(address,url))selected else transport.page(url)
            // This root has already been observed; detail pages can still
            // use the normal authorized renderer and independent probes.
            override fun rendered(url:String)=if(AdaptiveProviderUrl.sameSelection(address,url))null else transport.rendered(url)
        }
        val probe=AdaptiveProbePass(evidence,{!stop()})
        val engine=AdaptiveProviderEngine(probe,null,{samePublisher(source.url,it)}).useCatalogueContinuation{page->
            observedContinuation(page,source,true,pagination)
        }
        var combined:AdaptiveCatalog?=null
        val covered=generic.toMutableSet()
        for(route in useful){
            active(stop)
            if(covered.containsAll(staticEngine.observedListing(selected,listOf(route))))continue
            val result=try{
                AdaptiveGalleryAdapter.retainedCatalog(engine.catalog(address,listOf(route),continuation=address!=root))
            }catch(e:Exception){active(stop);null}?:continue
            if(result.recipe.listingSelector==null||result.verifiedRoutes.isEmpty())continue
            covered.addAll(result.entries.map{it.url})
            val previous=combined
            combined=if(previous==null)result else{
                val next=NexusDownloadV11CatalogueCoverage.reconcileCatalogue(
                    AdaptiveProviderEngine.Continuation(previous.next,previous.continuationBlocked,previous.explicitEnd),
                    AdaptiveProviderEngine.Continuation(result.next,result.continuationBlocked,result.explicitEnd))
                val verified=previous.verifiedRoutes+result.verifiedRoutes
                previous.copy(entries=(previous.entries+result.entries).distinctBy{it.url},
                    routes=previous.routes+result.routes.filterKeys{it !in previous.verifiedRoutes||it in result.verifiedRoutes},
                    verifiedRoutes=verified,samples=verified.size,next=next.address,
                    continuationBlocked=next.blocked,explicitEnd=next.explicitEnd)
            }
            if(covered.containsAll(expected))break
        }
        active(stop)
        combined?.let(recipes::catalogue)
        return Supplement(combined,!covered.containsAll(expected))
    }

    internal data class Candidate(val locator:String,val key:String,val mime:String,val sourcePage:String,val bytes:Long?,val sha:String?,
                                 val label:String?,val role:String?,val language:String?,val duration:Double?,val relativePath:String?=null,val volumeOrdinal:Int?=null,val version:String?=null,val resourceIdentity:String?=null,val requiredRelativePath:Boolean=true,
                                 val width:Int?=null,val height:Int?=null,val observedTag:String?=null,val audioFacts:String?=null,val languageAttested:Boolean=false,val languageConflict:Boolean=false,val browserBlob:String?=null)
    /** HTML source children are alternative encodings of one media
     * element, not additional works. Prefer actual declared dimensions,
     * bitrate and the browser's original order when those are unavailable.
     * Independent media elements and independently declared originals still
     * remain distinct. */
    internal fun selectedMediaSource(parent:Element):Element?{
        if(parent.normalName() !in setOf("video","audio"))return null
        fun known(e:Element):Boolean {
            val locator=listOf("data-original-url","data-download-url","data-file-url","src")
                .firstNotNullOfOrNull{e.attr(it).takeIf(String::isNotBlank)}?:return false
            val role=e.attr("data-kind").ifBlank{e.attr("data-role")}.lowercase(Locale.ROOT)
            if(role in setOf("preview","trailer","sample","thumbnail","excerpt"))return false
            val media=mime(locator,e.attr("type"))?:return false
            return if(parent.normalName()=="video")media.startsWith("video/")||manifest(media) else media.startsWith("audio/")
        }
        // Per HTML media selection semantics, a src directly on the parent
        // selects that resource, independently of child source fallbacks.
        if(known(parent))return parent
        val ranked=parent.children().filter{it.normalName()=="source"&&known(it)}
        if(parent.normalName()=="video"){
            val renditions=ranked.map{e->
                fun dimension(key:String)=e.attr("data-$key").ifBlank{e.attr(key)}.toIntOrNull()?.takeIf{it>0}
                NexusVideoEditionPolicy.Rendition(dimension("width"),dimension("height"),
                    e.attr("data-bitrate").ifBlank{e.attr("bitrate")}.toLongOrNull()?.takeIf{it>0},
                    NexusVideoEditionPolicy.declaration(e.attr("data-censorship").ifBlank{e.attr("data-edition")}))
            }
            return NexusVideoEditionPolicy.choose(renditions)?.let{ranked[it]}
        }
        // Audio encodings retain bitrate ordering. No video-specific
        // edition rule or track grouping is applied to an audio element.
        return ranked.withIndex().maxWithOrNull(compareBy<IndexedValue<Element>>{
            it.value.attr("data-bitrate").ifBlank{it.value.attr("bitrate")}.toLongOrNull()?:0L}.thenBy{-it.index})?.value
    }
    /** A search engine can identify the selected publication itself even
     * when the same page also presents associated catalogue cards. Do not
     * discard the selected work merely because related cards were found.
     * Positive selected structured original membership, not generic DOM
     * images or related links, is required for this extra self card. */
    internal fun selectedSearchPublication(doc:Document,source:Source,r:JSONObject):Boolean{
        val selected=subjects(doc)
        val publicationTypes=mediaTypes+setOf("ImageGallery","BlogPosting","SocialMediaPosting","CreativeWork",
            "VisualArtwork","Photograph","Article","Movie","MusicRecording","MusicAlbum","Book","ComicStory","VideoGame","SoftwareApplication")
        val publication=selected.filter{row->types(row).any{it in publicationTypes}}
        return !selectedAttachmentGraphIncomplete(doc)&&selectedRosterAuthority(publication)&&
            selectedMembers(doc,source,r,publication).isNotEmpty()
    }
    private fun selectedMembers(doc:Document,source:Source,r:JSONObject,entities:List<JSONObject> = subjects(doc)):List<Candidate>{
        val declared=NexusDownloadV11AdaptiveBook.format(doc,entities)
        val siteFormat=meta(source).optString("bookFormat")
        val standaloneBooks=source.module=="Books"&&(declared=="written"||declared==null&&siteFormat=="written")&&
            !NexusDownloadV11AdaptiveBook.hasRoster(doc,entities)
        return members(doc,r,entities,standaloneBooks,captureBookLanguage=source.module=="Books")
    }
    internal fun members(doc:Document,r:JSONObject,subjects:List<JSONObject>,standaloneBooks:Boolean=false,includeDom:Boolean=true,captureBookLanguage:Boolean=false):List<Candidate>{
        val result=linkedMapOf<String,Candidate>()
        val locators=hashSetOf<String>()
        val locatorKeys=hashMapOf<String,String>()
        fun add(raw:String?,key:String?,type:String?,name:String?,size:Long?,sha:String?,role:String?,lang:String?,seconds:Double?,relativePath:String?=null,volumeOrdinal:Int?=null,version:String?=null,resourceIdentity:String?=null,requiredRelativePath:Boolean=true,audioFacts:JSONObject?=null,standaloneAttachment:Boolean=false,languageAttested:Boolean=false){
            val url=raw?.let{AdaptiveProviderUrl.resolve(doc.location(),it)}?:return
            val standalone=if(standaloneBooks&&standaloneAttachment)NexusDownloadV11WrittenProse.declaredMime(name.orEmpty(),pathLeaf(url),type)else null
            val m=standalone?:mime(url,type)?:return
            if(role?.lowercase() in setOf("preview","trailer","sample","thumbnail","excerpt"))return
            // A stable source locator or independently named member is
            // required. A signed CDN URL is never retained in the catalogue.
            val id=key?.trim()?.takeIf{it.isNotBlank()&&!it.any(Char::isISOControl)&&(!it.contains("://")||safe(it))}?:url.takeIf(::safe)?:return
            val item=Candidate(url,id,m,doc.location(),size?.takeIf{it>0},sha?.takeIf(extentPattern::matches)?.lowercase(),
                name,role,lang,seconds,relativePath,volumeOrdinal,version,resourceIdentity,requiredRelativePath,
                audioFacts=audioFacts?.takeIf{m.startsWith("audio/")&&(it.optString("audioCreditScope")=="recording"||it.optString("audioKind")=="audiobook")}?.toString(),
                languageAttested=languageAttested)
            // Distinct same-name media and cuts stay distinct. Ambiguous
            // alternative locators for the same publisher slot are retained
            // separately unless exact publisher byte digest proves equality.
            if(!locators.add(url)){
                // Repeated locator markup is not another recording. A
                // conflicting explicit recording witness for the same
                // locator is unresolved, never first-wins attribution.
                val existingKey=locatorKeys[url]
                val existing=existingKey?.let{result[it]}
                if(existingKey!=null&&existing!=null){
                    val oldLang=NexusDownloadV11BookLanguage.language(existing.language).takeIf{existing.languageAttested}
                    val newLang=NexusDownloadV11BookLanguage.language(item.language).takeIf{item.languageAttested}
                    val conflict=existing.languageConflict||oldLang!=null&&newLang!=null&&oldLang!=newLang
                    result[existingKey]=existing.copy(
                        audioFacts=if(existing.audioFacts!=null&&item.audioFacts!=null&&existing.audioFacts!=item.audioFacts)null else existing.audioFacts?:item.audioFacts,
                        language=if(conflict)null else if(oldLang==null&&newLang!=null)item.language else existing.language,
                        languageAttested=!conflict&&(oldLang!=null||newLang!=null),languageConflict=conflict)
                }
                return
            }
            val prior=result[id]
            if(prior==null){result[id]=item;locatorKeys[url]=id}
            else if(prior.locator!=item.locator&&!(prior.sha!=null&&prior.sha==item.sha)){
                val alternate=id+"|"+digest(item.locator)
                result[alternate]=item.copy(key=alternate);locatorKeys[url]=alternate
            }
        }
        data class Visit(val row:JSONObject,val parentRecording:JSONObject?,val nested:Boolean)
        val pending=java.util.ArrayDeque<Visit>()
        for(row in subjects.asReversed())pending.add(Visit(row,null,false))
        while(pending.isNotEmpty()){
            val (row,parentRecording,nested)=pending.removeLast()
            com.azrael.galleryflow.AdaptiveCatalogueResources.check(0L,pending.size.toLong())
            val declared=types(row)
            val facts=audioCreditFacts(row)
            // Only a selected MusicRecording and its exact associated
            // AudioObject may inherit the recording witness. Album-wide
            // metadata cannot be passed as a recording role.
            val current=when{
                facts.optString("audioKind")=="audiobook"||facts.optString("audioCreditScope")=="recording"->facts
                "MusicAlbum" in declared||"MusicRecording" in declared->null
                else->parentRecording
            }
            if(declared.any{it in mediaTypes}){
                add(opt(row,"contentUrl"),opt(row,"identifier")?:opt(row,"@id"),opt(row,"encodingFormat"),opt(row,"name"),
                    opt(row,"contentSize")?.toLongOrNull(),opt(row,"sha256"),opt(row,"additionalType"),opt(row,"inLanguage"),duration(row),opt(row,"path"),(opt(row,"volumeNumber")?:opt(row,"position"))?.toIntOrNull()?.takeIf{it>0},opt(row,"version"),opt(row,"resourceIdentity"),row.optBoolean("requiredRelativePath",true),current,standaloneAttachment=declared.any{it in setOf("DigitalDocument","MediaObject")},languageAttested=captureBookLanguage&&opt(row,"inLanguage")!=null)
            }
            // Only explicitly declared members of the selected work; no
            // related/recommended works or thumbnailUrl promoted to original.
            for(child in NexusDownloadV11AttachmentGraph.children(row,nested).asReversed())
                pending.add(Visit(child,current,true))
        }
        if(!includeDom)return result.values.toList()
        val selected=opt(r,"memberSelector")?:mediaSelector
        val selectedParents=hashSetOf<Element>()
        for(initial in doc.select(selected)){
            if(initial.closest(excludedSelector)!=null)continue
            val mediaParent=when{
                initial.normalName() in setOf("video","audio")->initial
                initial.normalName()=="source"->initial.parent()?.takeIf{it.normalName() in setOf("video","audio")}
                else->null
            }
            if(mediaParent!=null&&!selectedParents.add(mediaParent))continue
            val element=if(mediaParent!=null)selectedMediaSource(mediaParent)?:continue else initial
            val tag=element.normalName()
            // Never promote preview image/srcset by a broad learned selector.
            val raw=when{
                element.hasAttr("data-original-url")->element.attr("data-original-url")
                element.hasAttr("data-download-url")->element.attr("data-download-url")
                element.hasAttr("data-file-url")->element.attr("data-file-url")
                element.hasAttr("href")->element.attr("href")
                element.hasAttr("content")&&element.attr("itemprop")=="contentUrl"->element.attr("content")
                element.hasAttr("src")&&(tag in setOf("video","source","audio","track")||opt(r,"memberSelector")!=null)->element.attr("src")
                else->null
            }
            val key=opt(r,"memberIdAttribute")?.let{attribute->
                mediaParent?.attr(attribute)?.takeIf(String::isNotBlank)?:element.attr(attribute).takeIf(String::isNotBlank)
            }?:mediaParent?.attr("data-original-id")?.takeIf(String::isNotBlank)
                ?:element.attr("data-original-id").takeIf(String::isNotBlank)
            val role=element.attr("data-kind").ifBlank{element.attr("data-role")}
                .ifBlank{mediaParent?.attr("data-kind").orEmpty().ifBlank{mediaParent?.attr("data-role").orEmpty()}}.takeIf(String::isNotBlank)
            val label=element.attr("download").ifBlank{element.attr("title")}.takeIf(String::isNotBlank)
            val lang=if(tag=="track")element.attr("srclang") else if(captureBookLanguage)element.attr("hreflang").ifBlank{element.attr("lang")}else element.attr("lang")
            add(raw,key,element.attr("type").takeIf(String::isNotBlank),label,
                element.attr("data-bytes").toLongOrNull(),element.attr("data-sha256"),role,lang.takeIf(String::isNotBlank),
                element.attr("data-duration").toDoubleOrNull(),element.attr("data-relative-path").takeIf(String::isNotBlank),element.attr("data-volume-number").ifBlank{element.attr("data-position")}.toIntOrNull()?.takeIf{it>0},element.attr("data-version").takeIf(String::isNotBlank),element.attr("data-resource-identity").takeIf(String::isNotBlank),element.attr("data-required-relative-path")!="false",standaloneAttachment=element.hasAttr("download")||
                    element.attr("rel").split(Regex("\\s+")).any{it.equals("original",true)}||element.hasAttr("data-original-url")||
                    element.hasAttr("data-download-url")||element.hasAttr("data-file-url"),
                languageAttested=captureBookLanguage&&tag=="a"&&element.attr("hreflang").isNotBlank())
        }
        if(NexusDownloadV11Rendered.liveEvidence(doc))for(actual in NexusDownloadV11BrowserBlob.observe(doc)){
            val spec=actual.spec
            if(result.containsKey(spec.key)||actual.href in locators)continue
            result[spec.key]=Candidate(actual.href,spec.key,spec.mime,spec.page,spec.bytes,spec.sha,spec.name,"original",
                actual.language,null,version=spec.revision.takeIf{it.isNotBlank()},languageAttested=captureBookLanguage&&actual.language!=null,
                browserBlob=spec.wire().toString())
            locators.add(actual.href)
        }
        return result.values.toList()
    }
    private val selectedGraphs=java.util.WeakHashMap<Document,NexusDownloadV11AttachmentGraph.Resolution>()
    private fun selectedGraph(doc:Document):NexusDownloadV11AttachmentGraph.Resolution{
        synchronized(selectedGraphs){selectedGraphs[doc]?.let{return it}}
        val result=NexusDownloadV11AttachmentGraph.resolve(doc,structured(doc))
        synchronized(selectedGraphs){selectedGraphs[doc]=result}
        return result
    }
    internal fun subjects(doc:Document):List<JSONObject> = selectedGraph(doc).rows
    internal fun selectedAttachmentGraphIncomplete(doc:Document):Boolean=selectedGraph(doc).incomplete
    /** Actual selected typed membership, not generic page recommendations. */
    internal fun selectedRosterAuthority(entities:List<JSONObject>):Boolean=entities.any{
        objects(it.opt("hasPart")).isNotEmpty()||objects(it.opt("associatedMedia")).isNotEmpty()||
            types(it).any{type->type in mediaTypes}&&opt(it,"contentUrl")!=null
    }
    private fun explicitKind(row:JSONObject?,doc:Document):String{
        val source=opt(row?:JSONObject(),"additionalType")?:doc.selectFirst("[data-work-kind]")?.attr("data-work-kind")
        return NexusVideoEditionPolicy.workKind(source)
    }
    /** Preserve only explicitly stated recording/release identities and
     * attributed roles. An artist, band or album publisher never implies
     * a vocalist. Release-wide credits are not track-specific credits. */
    internal fun audioCreditFacts(row:JSONObject):JSONObject{
        val kind=types(row)
        val recording="MusicRecording" in kind
        val release="MusicAlbum" in kind
        val result=JSONObject()
        if(kind.any{it in setOf("Audiobook","AudioBook")})return result.put("audioKind","audiobook")
        if(recording==release)return result
        val identity=if(recording)opt(row,"recordingId")?:opt(row,"isrcCode")?:opt(row,"identifier")
            else opt(row,"releaseId")?:opt(row,"identifier")
        identity?.let{result.put(if(recording)"recordingId"else "releaseId",it)}
        if(recording&&identity!=null)result.put("recordingIdentityEvidence","publisher-declared")
        fun exactNames(value:Any?):List<String> = when(value){
            is String->listOf(value.trim()).filter(String::isNotBlank)
            is JSONArray->List(value.length()){value.opt(it)}.flatMap(::exactNames)
            is JSONObject->listOfNotNull(opt(value,"name"))
            else->emptyList()
        }
        val people=(exactNames(row.opt("byArtist"))+exactNames(row.opt("performer"))+exactNames(row.opt("artist"))).distinct()
        people.singleOrNull()?.let{result.put(if(recording)"artist"else "releaseArtist",it)}
        if(people.size>1)result.put(if(recording)"artists"else "releaseArtists",JSONArray(people))
        val records=objects(row.opt("credits")).map{it to false}+objects(row.opt("performer")).map{it to true}+
            objects(row.opt("byArtist")).map{it to true}
        val actual=records.mapNotNull{(credit,directPerson)->
            val role=opt(credit,"role")?:opt(credit,"roleName")?:return@mapNotNull null
            val explicitId=opt(credit,"artistId")
            val nested=credit.optJSONObject("artist")?:credit.optJSONObject("byArtist")?:credit.optJSONObject("performer")
            val person=nested?:credit.takeIf{directPerson||explicitId!=null}?:return@mapNotNull null
            // A Role node's own @id is not an artist identity.
            val id=explicitId?:opt(person,"artistId")?:opt(person,"id")?:opt(person,"@id")?:return@mapNotNull null
            val name=opt(person,"name")?:opt(credit,"artist")?:return@mapNotNull null
            JSONObject().put("artistId",id).put("name",name).put("role",role)
        }.distinctBy{it.toString()}
        if(actual.isNotEmpty())result.put(if(recording)"credits"else "releaseCredits",JSONArray(actual))
        return result.put("audioCreditScope",if(recording)"recording"else "release")
    }
    internal fun info(doc:Document,selected:List<JSONObject>):JSONObject{
        val first=selected.firstOrNull()?:JSONObject()
        val creator=tagged(first,"creator")?:tagged(first,"author")?:doc.selectFirst("meta[name=author]")?.attr("content")
        // Preserve actual participant credits separately from the publishing
        // account. A title or a creator handle alone does not establish a
        // named person's presence in a work.
        val creditedNames=listOf("actor","performer","byArtist").flatMap{field->
            strings(first.opt(field))+objects(first.opt(field)).mapNotNull{opt(it,"name")}
        }.distinctBy{it.lowercase(Locale.ROOT)}
        val tags=(strings(first.opt("keywords"))+doc.select("a[rel=tag]").map(Element::text)).distinct()
        val cover=stable(doc.location(),opt(first,"thumbnailUrl")?:doc.selectFirst("meta[property=og:image]")?.attr("content"))
        return JSONObject().put("workUrl",doc.location()).put("tags",JSONArray(tags)).apply{
            // Only selected work JSON-LD keywords are publisher-attributed
            // semantic positives. Generic page navigation tags/search terms
            // remain catalogue metadata, not visual training observations.
            if(selected.isNotEmpty()){
                val words=strings(first.opt("keywords")).filter(String::isNotBlank).distinct()
                val description=opt(first,"description")
                if(words.isNotEmpty()||!description.isNullOrBlank())put("publisherTagEvidence",JSONObject()
                    .put("kind","structured-selected-work").put("aliases",JSONArray(words.map{JSONArray(listOf(it))}))
                    .put("description",description?:JSONObject.NULL).put("publicationScope","work"))
            }
            creator?.takeIf(String::isNotBlank)?.let{put("creator",it)}
            if(creditedNames.isNotEmpty())put("creditedNames",JSONArray(creditedNames))
            // Only names explicitly attached to the selected work or to
            // its actual creator/performer objects become alias evidence.
            val aliases=(strings(first.opt("alternateName"))+NexusDownloadSearchRelevance.declaredReadingNames(first)+
                listOf("creator","author","byArtist","actor","performer").flatMap{field->
                    objects(first.opt(field)).flatMap{person->strings(person.opt("alternateName"))+
                        NexusDownloadSearchRelevance.declaredReadingNames(person)}
                }).filter(String::isNotBlank).distinct()
            if(aliases.isNotEmpty())put("aliases",JSONArray(aliases))
            val exactHandles=linkedSetOf<String>()
            val typedAliases=listOf("creator","author","byArtist","actor","performer").flatMap{field->
                objects(first.opt(field)).map{person->
                    val names=listOfNotNull(opt(person,"name"))+strings(person.opt("alternateName"))+
                        NexusDownloadSearchRelevance.declaredReadingNames(person)
                    val profile=listOfNotNull(opt(person,"url"),opt(person,"@id")).mapNotNull{stable(doc.location(),it)}
                        .mapNotNull{NexusDownloadSearchRelevance.creatorProfileHandle(doc.location(),it)}.distinct()
                    // A single typed selected creator profile is direct
                    // identity evidence even when its display name is absent.
                    profile.singleOrNull()?.let(exactHandles::add)
                    if(profile.size>1)names else names+profile
                }
            }
            // A unique explicit author link, backed by an actual selected
            // creator name, may identify a blog/profile handle when the
            // display name is in a different script. No media link, generic
            // navigation or transport slug is accepted as creator evidence.
            val authoredLinks=doc.select("a[rel=author], link[rel=author]").filter{it.closest(excludedSelector)==null}
                .mapNotNull{el->stable(doc.location(),el.attr("href"))}.distinct()
            val relAuthor=if(!creator.isNullOrBlank()&&authoredLinks.size==1)
                NexusDownloadSearchRelevance.creatorProfileHandle(doc.location(),authoredLinks.single())?.let{listOf(creator,it)}
                else null
            relAuthor?.getOrNull(1)?.let(exactHandles::add)
            if(exactHandles.isNotEmpty())put("publisherCreatorHandles",JSONArray(exactHandles.toList()))
            val aliasGroups=(listOf(listOfNotNull(opt(first,"name"))+strings(first.opt("alternateName"))+
                NexusDownloadSearchRelevance.declaredReadingNames(first))+typedAliases+listOfNotNull(relAuthor))
                .map{it.filter(String::isNotBlank).distinct()}.filter{it.size>1}
            if(aliasGroups.isNotEmpty())put("searchIdentityAliases",JSONArray(aliasGroups.map{JSONArray(it)}))
            if(selected.isNotEmpty()){
                val creditWitnesses=NexusDownloadCreatorProfileEvidence.credits(doc,selected,structured(doc))
                if(creditWitnesses.length()>0)put("publisherCreatorEvidence",creditWitnesses)
            }



            val naming=NexusAcquiredNaming.extract(first,doc.location())
            if(naming.length()>0)put("publisherNaming",naming)
            if(types(first).any{it in setOf("Audiobook","AudioBook")})put("audioKind","audiobook")
            val audio=audioCreditFacts(first)
            audio.keys().forEach{field->put(field,audio.get(field))}
            cover?.let{address->
                put("cover",address)
                // OG dimensions may describe only the exact corresponding
                // single publisher image, not a different release member.
                val image=doc.select("meta[property=og:image]").singleOrNull()?.attr("content")
                if(stable(doc.location(),image)==address){
                    val width=doc.select("meta[property=og:image:width]").singleOrNull()?.attr("content")?.toIntOrNull()
                    val height=doc.select("meta[property=og:image:height]").singleOrNull()?.attr("content")?.toIntOrNull()
                    if(width!=null&&height!=null&&width>0&&height>0)put("coverWidth",width).put("coverHeight",height)
                }
            }
            // Only a selected publication's explicitly designated sample is
            // playable as a source preview. Never infer one from an original.
            val mediaSamples=selected.flatMap{row->
                listOf("preview","sample","previewUrl","sampleUrl","trailer").flatMap{field->
                    val declared=row.opt(field)
                    val candidates=objects(declared).mapNotNull{item->
                        val url=stable(doc.location(),opt(item,"contentUrl"))?:return@mapNotNull null
                        val type=mime(url,opt(item,"encodingFormat"))?:return@mapNotNull null
                        url to type
                    }
                    candidates+strings(declared).mapNotNull{raw->
                        val url=stable(doc.location(),raw)?:return@mapNotNull null
                        val type=mime(url)?:return@mapNotNull null
                        url to type
                    }
                }
            }.filter{(url,type)->url.startsWith("https://")&&(type.startsWith("audio/")||type.startsWith("video/"))}.distinct()
            mediaSamples.singleOrNull()?.let{(url,type)->put("downloadPreview",JSONObject()
                .put("url",url).put("mime",type).put("referer",doc.location())
                .put("evidence","selected-publisher-preview"))}
            duration(first)?.let{put("durationSeconds",it)}
            tagged(first,"partOfSeries")?.let{put("series",it)}
            NexusPublicIdentityLead.extract(selected)?.let{put(NexusPublicIdentityLead.FIELD,it.json())}
            NexusDepictionIndependence.extract(selected)?.let{put(NexusDepictionIndependence.FIELD,it.wire())}
            NexusNamedRegionSource.extract(selected)?.let{put(NexusNamedRegionSource.FIELD,it)}
            NexusPublicRegionAnnotation.extract(selected,structured(doc))?.let{put(NexusPublicRegionAnnotation.FIELD,it)}
            opt(first,"episodeNumber")?.let{put("episode",it)}
            opt(first,"inLanguage")?.let{put("language",it)}
            if(types(first).any{it in setOf("VideoGame","Game")}||first.has("gamePlatform")){
                val declared=NexusGameLanguage.declared(first.opt("inLanguage"))
                if(declared.isNotEmpty()){
                    put("publisherGameLanguages",JSONArray(declared.toList()))
                    put("language",if("en" in declared)"en" else declared.joinToString(","))
                }
            }
            NexusDownloadV11BookOrigin.evidence(doc,selected)?.let{authority->
                put("publisherBookOrigin",authority)
                // The selected work may express inLanguage as a typed
                // Language object or a localized explicit language name.
                // Its verified normalized edition-language evidence is
                // the authority, not the raw catalogue JSON representation.
                if(authority.optString("state")!="conflicting")
                    authority.optString("editionLanguage").takeIf{it.isNotBlank()&&it!="null"}?.let{put("language",it)}
                authority.optString("originalLanguage").takeIf{it.isNotBlank()&&it!="null"}?.let{put("sourceLanguage",it)}
            }
            NexusDownloadV11BookOrigin.identityEvidence(doc,selected)?.let{put("selectedBookIdentity",it)}
            opt(first,"originalAudioLanguage")?.let{put("originalAudioLanguage",it)}
            opt(first,"datePublished")?.let{put("publishedAt",it)}
            opt(first,"dateModified")?.let{put("modifiedAt",it)}
            opt(first,"identifier")?.let{put("publisherIdentity",it)}
            for(key in listOf("position","volumeNumber","bookEdition","bookKind","translationEdition","gamePlatform","releaseRole","gameVersion","releaseVersion","version"))opt(first,key)?.let{put(key,it)}
            tagged(first,"translator")?.let{put("translator",it)}
            first.optJSONObject("compatibleBase")?.let{put("compatibleBase",it)}
            first.optJSONArray("dependencies")?.let{put("dependencies",it)}
            val related=listOf("sequel","prequel","spinOff","adaptation","adaptationOf","isBasedOn","isPartOf","hasPart","workTranslation","translationOfWork","citation","relatedLink").flatMap{key->
                objects(first.opt(key)).mapNotNull{row->
                    val declaredTypes=types(row)
                    // hasPart in a media roster describes a required asset,
                    // not another independently acquirable creative work.
                    if(key=="hasPart"&&(declaredTypes.isEmpty()||declaredTypes.any{it in mediaTypes}))return@mapNotNull null
                    stable(doc.location(),subject(row))?.let{url->
                        JSONObject().put("relation",key).put("url",url).put("title",opt(row,"name"))
                            .put("types",JSONArray(declaredTypes.toList()))
                            .put("identifier",opt(row,"identifier")?:row.optJSONObject("identifier")?.optString("value"))
                            .put("language",opt(row,"inLanguage")).put("sourceWorkUrl",doc.location()).apply{
                                for(field in listOf("position","volumeNumber","bookEdition","bookKind","translationEdition","gamePlatform","version"))opt(row,field)?.let{put(field,it)}
                                tagged(row,"translator")?.let{put("translator",it)}
                            }
                    }
                }
            }
            val exactBookRelations=if(types(first).any{it in setOf("Book","Novel","Manuscript","ComicStory","ComicIssue","GraphicNovel")}){
                listOf("workTranslation","translationOfWork").flatMap{relation->
                    val raw=when(val value=first.opt(relation)){
                        is String->listOf(value)
                        is JSONArray->(0 until value.length()).mapNotNull{value.opt(it) as? String}
                        else->emptyList()
                    }
                    raw.mapNotNull{urlValue->stable(doc.location(),urlValue)?.takeUnless{AdaptiveProviderUrl.sameSelection(doc.location(),it)}
                        ?.let{url->JSONObject().put("relation",relation).put("url",url).put("sourceWorkUrl",doc.location())}}
                }+NexusDownloadV11BookOrigin.domRelations(doc)
            }else emptyList()
            val allRelated=(related+exactBookRelations).distinctBy{it.toString()}
            if(allRelated.isNotEmpty())put("related",JSONArray(allRelated))
        }
    }
    private fun expectedCount(doc:Document,selected:List<JSONObject>,key:String):Int?=
        selected.mapNotNull{it.opt(key)?.toString()?.toIntOrNull()?.takeIf{n->n>=0}}.distinct().singleOrNull()
            ?:key.replace(Regex("[A-Z]")){"-"+it.value.lowercase(Locale.ROOT)}.let{attribute->
                doc.selectFirst("[data-$attribute]")?.attr("data-$attribute")?.toIntOrNull()?.takeIf{it>=0}
            }
    private fun workMember(source:Source,workId:String,title:String,c:Candidate,index:Int):Member{
        val identity=digest(source.id+"\n"+workId+"\n"+c.key)
        val transient=!safe(c.locator)
        val metadata=JSONObject().put("referer",c.sourcePage).put("memberKey",c.key).put("sourcePage",c.sourcePage).put("index",index)
            .put("refreshLocator",transient)
        if(source.module=="Books")c.volumeOrdinal?.let{metadata.put("volumeOrdinal",it)}
        c.label?.let{metadata.put("title",it)};c.role?.let{metadata.put("role",it)};c.language?.let{metadata.put("language",it)};c.duration?.let{metadata.put("durationSeconds",it)}
        if(source.module=="Audio")c.audioFacts?.let{raw->
            val facts=JSONObject(raw)
            if(facts.optString("audioCreditScope")=="recording"||facts.optString("audioKind")=="audiobook")facts.keys().forEach{field->metadata.put(field,facts.get(field))}
        }
        val name=filename(c.label?.substringBeforeLast('.')?.takeIf{it.isNotBlank()}?:title,identity,extension(c.mime,c.locator))
        val relative=c.relativePath?.takeIf{path->source.module in setOf("Games","3D Assets")&&path.split('/').all{
            it.isNotBlank()&&it !in setOf(".","..")&&!it.contains(clean)&&!it.endsWith('.')
        }}?:name
        c.relativePath?.let{
            metadata.put("publisherRelativePathInvalid",relative!=it)
            if(relative==it)metadata.put("publisherRelativePath",it)
        }
        c.version?.let{metadata.put("version",it)}
        c.resourceIdentity?.let{metadata.put("resourceIdentity",it)}
        metadata.put("requiredRelativePath",c.requiredRelativePath)
        c.width?.let{metadata.put("width",it)}
        c.height?.let{metadata.put("height",it)}
        c.observedTag?.let{metadata.put("observedTag",it)}
        c.browserBlob?.let{metadata.put("explicitBrowserBlob",JSONObject(it))}
        if(source.module=="Books"&&(c.languageAttested||c.languageConflict))NexusDownloadV11BookLanguage.memberEvidence(identity,if(transient)c.sourcePage else c.locator,c.key,c.sourcePage,c.language,c.languageConflict)?.let{metadata.put("sourceLanguageEvidence",it)}
        return Member(identity,if(transient)c.sourcePage else c.locator,name,if(manifest(c.mime))"video/mp4" else c.mime,c.bytes.takeUnless{manifest(c.mime)},c.sha.takeUnless{manifest(c.mime)},
            if(c.browserBlob!=null)"browser-blob" else if(manifest(c.mime))"segment-video" else if(transient)"web-refresh" else "direct",metadata.toString(),relative)
    }
    internal fun matchQuery(work:Work,query:String?):Boolean{
        if(query.isNullOrBlank())return true
        val row=JSONObject(work.metadata)
        return NexusDownloadSearchRelevance.qualifiedWork(query,work.title,row,work.members.map{it.url})
    }
    private fun inspect(context:Context,source:Source,card:Card,r:JSONObject,recipes:NexusDownloadV11RecipeMemory.Session,stop:()->Boolean):Work{
        var firstObserved=page(context,source,card.url,stop){doc->
            selectedMembers(doc,source,r).isNotEmpty()||subjects(doc).isNotEmpty()||
                NexusDownloadV11Rendered.positiveEvidence(doc)
        }
        if(!NexusDownloadV11Rendered.liveEvidence(firstObserved)&&selectedMembers(firstObserved,source,r).isEmpty()&&
            !(source.module=="Books"&&NexusDownloadV11AdaptiveBook.hasRoster(firstObserved,subjects(firstObserved)))&&
            !SiteSession.explicitlyDisconnected(context,card.url)){
            val live=try{NexusDownloadV11Rendered.page(context,source.url,card.url,stop){doc->
                NexusDownloadV11BrowserBlob.observe(doc).isNotEmpty()&&selectedMembers(doc,source,r).isNotEmpty()
            }}catch(e:Exception){active(stop);null}
            if(live!=null)firstObserved=live
        }
        val observedBook=source.module=="Books"&&NexusDownloadV11AdaptiveBook.hasRoster(firstObserved,subjects(firstObserved))
        var memberPagination=NexusDownloadV11CataloguePagination(firstObserved.location(),null)
        val earlyAccess=NexusDownloadPublisherAccess.assess(subjects(firstObserved),firstObserved,
            selectedMembers(firstObserved,source,r).isNotEmpty())
        val first=if(!earlyAccess.blocksAcquisition&&!observedBook&&opt(r,"memberNextSelector")==null)
            improvePagination(context,source,firstObserved,r,false,stop,memberPagination) else firstObserved
        val entities=subjects(first)
        val data=info(first,entities)
        data.put("publisherSelectedTypes",JSONArray(entities.flatMap(::types).distinct()))
        val access=NexusDownloadPublisherAccess.assess(entities,first,selectedMembers(first,source,r).isNotEmpty())
        data.put("publisherAccess",access.wire())
        if(selectedAttachmentGraphIncomplete(first))data.put("publisherAttachmentGraphIncomplete",true)
        if(source.module=="Books")NexusDownloadV11AdaptiveBook.format(first,entities)?.let{data.put("bookFormat",it)}
        val title=entities.firstNotNullOfOrNull{opt(it,"name")}?:first.selectFirst("h1")?.text()?.takeIf(String::isNotBlank)
            ?:first.title().ifBlank{card.title}
        // The landing selection stays stable across recovery. Publisher
        // identifiers are retained as evidence, not silently substituted for
        // the work key midway through a pending page.
        val declared=card.url
        card.id?.let{data.put("catalogueIdentity",it)}
        data.put("catalogueLocator",declared)
        val publisherVersion=entities.firstNotNullOfOrNull{opt(it,"version")}
        val edition=publisherVersion?:opt(r,"edition")?:"source-original"
        // A selected publisher's explicit stable work identifier and exact
        // version, not a local recipe's edition string or a title match.
        val publisherWitness=entities.filter{opt(it,"version")==publisherVersion}.mapNotNull{opt(it,"identifier")}.distinct().singleOrNull()
        if(source.module=="Books"){
            // An explicit unique currently observed direct Book identity
            // and revision, not a recipe/local edition value or an
            // unrelated selected graph child, may fence volume metadata.
            val direct=entities.filter{row->subject(row)?.let{raw->
                AdaptiveProviderUrl.resolve(first.location(),raw)?.let{AdaptiveProviderUrl.sameSelection(first.location(),it)}==true
            }==true}
            val ids=direct.mapNotNull{opt(it,"identifier")}.distinct()
            val revisions=direct.mapNotNull{opt(it,"version")}.distinct()
            if(ids.size==1&&revisions.size==1&&direct.any{opt(it,"identifier")==ids.single()&&opt(it,"version")==revisions.single()})
                data.put("publisherBookRevision",JSONObject().put("schema","nexus.publisher-book-revision/1")
                    .put("workUrl",first.location()).put("identifier",ids.single()).put("version",revisions.single()))
        }
        if(publisherVersion!=null&&!publisherWitness.isNullOrBlank()&&source.module in setOf("Artworks","Cosplays","Porn","Hentai"))
            data.put("publisherMediaEdition",JSONObject().put("schema","nexus.publisher-media-edition/1").put("sourceId",source.id)
                .put("landingUrl",declared).put("publisherIdentity",publisherWitness).put("version",publisherVersion))
        // A nonvideo comparison needs stronger direct subject custody; an
        // arbitrary related entity on a landing page cannot name its edition.
        if(source.module in setOf("Artworks","Cosplays","Audio")&&publisherVersion!=null){
            val direct=entities.filter{row->subject(row)?.let{raw->
                AdaptiveProviderUrl.resolve(first.location(),raw)?.let{AdaptiveProviderUrl.sameSelection(first.location(),it)}==true
            }==true}
            val directIds=direct.mapNotNull{opt(it,"identifier")}.distinct()
            val versions=direct.mapNotNull{opt(it,"version")}.distinct()
            if(directIds.size==1&&versions==listOf(publisherVersion)&&
                (source.module=="Audio"||publisherWitness==directIds.single())&&
                direct.any{opt(it,"identifier")==directIds.single()&&opt(it,"version")==publisherVersion}){
                data.put("publisherMediaEdition",JSONObject().put("schema","nexus.publisher-media-edition/1").put("sourceId",source.id)
                    .put("landingUrl",declared).put("publisherIdentity",directIds.single()).put("version",publisherVersion).put("directNonvideo",true))
            }
        }
        val id=digest(source.id+"\n"+declared+"\n"+edition)
        if(access.blocksAcquisition)return Work(id,source.id,source.module,title,source.id+":"+declared,edition,
            emptyList(),false,data.toString(),if(access.state==NexusDownloadPublisherAccess.State.PAID_ONLY)"paid-only" else "access-conflict")
        // The title page is an independently observed chapter roster,
        // not an image/album. Do not retry a media extractor on its TOC
        // or declare completeness from a cover. The specialist resolves
        // its exact chapter census through the same shared transport.
        val readerFormat=data.optString("bookFormat").ifBlank{meta(source).optString("bookFormat")}
        if(observedBook&&readerFormat in setOf("written","illustrated")&&
            selectedMembers(first,source,r,entities).none{it.mime in setOf("application/epub+zip","application/zip","application/vnd.comicbook+zip","application/pdf","text/plain")||
                it.mime in NexusDownloadV11WrittenProse.mimes})
            return Work(id,source.id,source.module,title,source.id+":"+declared,edition,emptyList(),false,
                data.put("bookFormat",readerFormat).put("inventoryState","chapter-roster-observed").toString(),readerFormat)
        val observed=linkedMapOf<String,Candidate>();val visited=hashSetOf<String>();val locators=hashSetOf<String>()
        val pageMembership=hashSetOf<String>()
        val firstRows=selectedMembers(first,source,r)
        val witness=NexusDownloadV11WorkPages.root(first,entities)
        val frontier=NexusDownloadV11WorkPages.firstRows(firstRows)?.let{firstDigest->
            witness?.let{authority->
                val binding=digest(source.module+"\n"+source.id+"\n"+source.url+"\n"+source.metadata+"\n"+declared+"\n"+
                    authority.identifier+"\n"+authority.version+"\n"+r.toString()+"\n"+firstDigest)
                NexusDownloadV11WorkPages(context,binding,first.location(),authority,stop)
            }
        }
        var current:Document?=first
        var memberAddress:String?=first.location()
        var blocked=false;var unresolvedBlob=false;var unresolvedGraph=false
        var scrollAuthority=false
        var scrollCounts:Map<String,Long>?=null
        while(memberAddress!=null){
            active(stop)
            val address=checkNotNull(memberAddress)
            if(!memberPagination.admitsCurrent(address)||!visited.add(address)){blocked=true;break}
            val cached=if(current==null)frontier?.read(address)else null
            val doc=if(cached!=null)null else current?:try{
                val observedPage=page(context,source,address,stop){candidate->selectedMembers(candidate,source,r).isNotEmpty()}
                if(opt(r,"memberNextSelector")==null)improvePagination(context,source,observedPage,r,false,stop,memberPagination)
                else observedPage
            }catch(e:Exception){active(stop);blocked=true;break}
            if(doc!=null&&!AdaptiveProviderUrl.sameSelection(address,doc.location())){blocked=true;break}
            val pageGraph=doc?.let(::selectedGraph)
            var actual=cached?.rows?:if(doc===first)firstRows else selectedMembers(checkNotNull(doc),source,r)
            var observedNext=if(cached!=null)AdaptiveProviderEngine.Continuation(cached.next,explicitEnd=cached.explicitEnd)
                else memberContinuation(checkNotNull(doc),source,r,memberPagination)
            var memberScroll=false
            // A selected work can itself be a dynamically populated album,
            // not just a catalogue of cards. Ordinary whole-work pagination
            // and its independent inventory proof must cover that roster too.
            if(doc!=null&&source.module!="Unassigned"&&NexusDownloadV11Rendered.scrollRequested(doc)&&
                (observedNext.address==null||observedNext.blocked)){
                memberScroll=true
                val result=NexusDownloadV11WorkScroll.observe(context,source,address,actual,frontier,checkNotNull(pageGraph),
                    extract={visible->selectedMembers(visible,source,r)},
                    selected=::subjects,graph={visible->selectedGraph(visible)},next={visible->memberContinuation(visible,source,r,memberPagination)},
                    explicitNext={visible->typedNextDeclarations(visible).isNotEmpty()||
                        visible.select("a[rel~=next],link[rel~=next],[data-next-url]").any{e->
                            e.closest(excludedSelector+",[hidden],[disabled],[aria-disabled=true],.disabled")==null&&
                                (e.attr("href").isNotBlank()||e.attr("data-next-url").isNotBlank())
                        }},stop=stop)
                actual=result.rows;observedNext=result.continuation
                if(result.contradictory)blocked=true
                if(result.graphIncomplete)unresolvedGraph=true
                if(!observedNext.blocked&&observedNext.explicitEnd){
                    scrollAuthority=true
                    if(visited.size==1)scrollCounts=result.counts
                }
            }else{
                if(pageGraph?.incomplete==true)unresolvedGraph=true
                if(doc!=null&&NexusDownloadV11BrowserBlob.unresolved(doc)){blocked=true;unresolvedBlob=true}
            }
            val signature=digest(actual.joinToString("\n"){it.key})
            if(actual.isEmpty()||!pageMembership.add(signature)){blocked=true;break}
            for(item in actual){
                if(!locators.add(item.locator)){
                    if(source.module=="Books"){
                        val pair=observed.entries.firstOrNull{it.value.locator==item.locator}
                        pair?.let{entry->
                            val previous=entry.value
                            val old=NexusDownloadV11BookLanguage.language(previous.language).takeIf{previous.languageAttested}
                            val fresh=NexusDownloadV11BookLanguage.language(item.language).takeIf{item.languageAttested}
                            if(item.languageConflict||previous.languageConflict||old!=null&&fresh!=null&&old!=fresh)
                                observed[entry.key]=previous.copy(language=null,languageAttested=false,languageConflict=true)
                        }
                    }
                    continue
                }
                val prior=observed[item.key]
                if(prior==null)observed[item.key]=item
                else if(prior.locator!=item.locator&&!(prior.sha!=null&&prior.sha==item.sha)){
                    // A distinct explicit member with conflicting locator
                    // cannot disappear merely because its slot label repeats.
                    val key=item.key+"|"+digest(item.locator)
                    observed.putIfAbsent(key,item.copy(key=key))
                }
            }
            val next=observedNext
            if(next.blocked){blocked=true;break}
            val target=next.address
            val opaque=target?.let{memberPagination.observedKey(address,it)}
            val scoped=target==null||safe(target)&&samePublisher(source.url,target)&&
                (memberPagination.knownSuccessor(address,target)||opaque!=null)&&target !in visited
            if(!scoped||cached!=null&&cached.cursorKey!=opaque){blocked=true;break}
            if(doc!=null&&doc!==first&&!unresolvedBlob&&!unresolvedGraph&&!memberScroll){
                frontier?.write(doc,actual,target,opaque,next.explicitEnd,subjects(doc))
            }
            if(opaque!=null&&memberPagination.retainedKey==null)
                memberPagination=NexusDownloadV11CataloguePagination(first.location(),opaque)
            current=null;memberAddress=target
        }
        var adaptiveAuthority=false
        if(observed.isEmpty()){
            // Existing learned extraction remains useful for ordinary
            // publishers that expose originals via a recognized custom
            // layout instead of schema.org or explicit download links.
            val native=try{AdaptiveProviderEngine(AdaptiveProbePass(transport(context,source,stop),{!stop()}),null,{samePublisher(source.url,it)})
                .album(source.url,card.url,recipes.candidates())}
            catch(e:Exception){active(stop);null}
            if(native!=null){
                for(original in native.originals){
                    val candidate=original.candidate
                    val key=candidate.url.takeIf(::safe)?:continue
                    observed[key]=Candidate(candidate.url,key,original.mime,candidate.page,original.expectedBytes,
                        null,null,null,null,null,width=original.width,height=original.height,observedTag=original.observedTag)
                }
                visited.addAll(native.pages)
                adaptiveAuthority=observed.size==native.originals.size&&observed.isNotEmpty()
                if(adaptiveAuthority){active(stop);recipes.album(native.recipe,native.promoteRecipe);if(!unresolvedBlob&&!unresolvedGraph)blocked=false}
            }
        }
        val candidates=observed.values.toList()
        val photos=candidates.count{it.mime.startsWith("image/")}
        val videos=candidates.count{it.mime.startsWith("video/")||manifest(it.mime)}
        val expectedPhotos=if(scrollCounts!=null)scrollCounts?.get("photoCount")?.takeIf{it in 0L..Int.MAX_VALUE.toLong()}?.toInt()else expectedCount(first,entities,"photoCount")
        val expectedVideos=if(scrollCounts!=null)scrollCounts?.get("videoCount")?.takeIf{it in 0L..Int.MAX_VALUE.toLong()}?.toInt()else expectedCount(first,entities,"videoCount")
        val expectedTotal=if(scrollCounts!=null)scrollCounts?.get("numberOfItems")?.takeIf{it in 0L..Int.MAX_VALUE.toLong()}?.toInt()else expectedCount(first,entities,"numberOfItems")
        val hasArchives=source.module=="Cosplays"&&candidates.any{kind(it.mime)==MediaKind.ARCHIVE}
        val archiveOnly=hasArchives&&candidates.size==1
        data.put("photoCount",expectedPhotos?:photos).put("videoCount",expectedVideos?:videos)
            .put("expectedPhotoCount",expectedPhotos).put("expectedVideoCount",expectedVideos).put("expectedTotal",expectedTotal)
            .put("publisherPages",JSONArray(visited.toList()))
        // A declared selected roster, exact explicit count or trusted site
        // recipe may establish completeness. A thumbnail-only page never can.
        val blobSpecs=candidates.mapNotNull{item->item.browserBlob?.let{NexusDownloadV11BrowserBlob.from(JSONObject(it))}}
        val declaredBlobRoster=NexusDownloadV11Rendered.liveEvidence(first)&&visited.size==1&&blobSpecs.size==candidates.size&&
            NexusDownloadV11BrowserBlob.declaredComplete(first,blobSpecs)
        val selectedRoster=declaredBlobRoster||selectedRosterAuthority(entities)
        val authority=r.optBoolean("completeInventory")||selectedRoster||scrollAuthority||
            (adaptiveAuthority&&(source.module!="Cosplays"||first.select("video,source[type^=video],[data-video-count]").isEmpty()))||expectedTotal!=null||
            (source.module=="Cosplays"&&expectedPhotos!=null&&expectedVideos!=null)
        // An explicitly observed archive is a physical source member,
        // not one photograph. Its declared internal media count must be
        // certified during extraction, including mixed direct+archive sets.
        val countsOkay=if(hasArchives)
            (expectedPhotos==null||photos<=expectedPhotos)&&(expectedVideos==null||videos<=expectedVideos)&&
                (expectedTotal==null||photos+videos<=expectedTotal)
            else (expectedPhotos==null||photos==expectedPhotos)&&(expectedVideos==null||videos==expectedVideos)&&
                (expectedTotal==null||candidates.size==expectedTotal)
        val complete=authority&&!blocked&&!unresolvedGraph&&countsOkay&&candidates.isNotEmpty()&&
            !(source.module=="Cosplays"&&!archiveOnly&&expectedPhotos==null&&expectedVideos==null&&!r.optBoolean("completeInventory")&&!selectedRoster&&!adaptiveAuthority&&!scrollAuthority)
        val members=candidates.mapIndexedNotNull{index,c->
            if(source.module in videoModules&&c.mime in subtitleTypes&&c.language?.lowercase(Locale.ROOT)?.let{it!="en"&&it!="eng"&&!it.startsWith("en-")}==true)null
            else workMember(source,id,title,c,index)
        }
        val finalAccess=NexusDownloadPublisherAccess.assess(entities,first,complete)
        data.put("publisherAccess",finalAccess.wire())
        if(finalAccess.blocksAcquisition)return Work(id,source.id,source.module,title,source.id+":"+declared,edition,
            emptyList(),false,data.toString(),if(finalAccess.state==NexusDownloadPublisherAccess.State.PAID_ONLY)"paid-only" else "access-conflict")
        data.put("declaredRosterComplete",complete).put("membershipDigest",digest(members.joinToString("\n"){it.id}))
        if(complete&&candidates.all{safe(it.locator)})
            data.put("searchPublisherWorkKey",digest(declared+"\n"+edition+"\n"+
                candidates.map{it.key+"\n"+it.locator+"\n"+it.mime}.sorted().joinToString("\n")))

        if(unresolvedGraph)data.put("publisherAttachmentGraphIncomplete",true).put("inventoryPending","Publisher selected attachment references are unresolved")
        else if(scrollAuthority)data.remove("publisherAttachmentGraphIncomplete")
        if(complete)frontier?.release(visited.filter{!AdaptiveProviderUrl.sameSelection(first.location(),it)})
        memberPagination.retainedKey?.let{data.put("publisherMemberCursorKey",it)}
        if(scrollAuthority)data.put("publisherScopedMemberScrollEnd",true)
        if(source.module=="Books"&&complete&&visited.size==1&&!adaptiveAuthority){
            // Exact selected typed Book/volume declares the whole actual
            // attachment roster. A generic page label or site language
            // is never authority for a different or partial payload set.
            val bookTypes=setOf("Book","ComicStory","ComicIssue","GraphicNovel","Manuscript","Novel","PublicationVolume")
            val selectedBook=entities.filter{entity->types(entity).any{it in bookTypes}&&
                subject(entity)?.let{stable(first.location(),it)}?.let{AdaptiveProviderUrl.sameSelection(first.location(),it)}==true&&
                opt(entity,"inLanguage")!=null&&(objects(entity.opt("hasPart")).isNotEmpty()||objects(entity.opt("associatedMedia")).isNotEmpty())}.singleOrNull()
            if(selectedBook!=null){
                val typed=this.members(first,JSONObject(),listOf(selectedBook),standaloneBooks=true,includeDom=false,captureBookLanguage=true)
                if(typed.isNotEmpty()&&typed.map{it.key to it.locator}.toSet()==candidates.map{it.key to it.locator}.toSet()&&typed.size==candidates.size)
                    NexusDownloadV11BookLanguage.editionEvidence(first.location(),members,checkNotNull(opt(selectedBook,"inLanguage")))?.let{data.put("sourceEditionLanguageEvidence",it)}
            }
        }
        val kind=if(source.module in videoModules){
            val declaredKind=explicitKind(entities.firstOrNull(),first)
            val primary=candidates.filter{it.mime.startsWith("video/")||manifest(it.mime)}
            val selected=primary.singleOrNull()
            val seconds=selected?.duration?:data.optDouble("durationSeconds",Double.NaN).takeIf{it.isFinite()&&it>0}
            val explicitPrimary=selectedRoster||expectedVideos==1||r.optBoolean("completeInventory")
            val established=NexusVideoEditionPolicy.observedPrimary(complete,primary.size,explicitPrimary,seconds,
                selected?.let{it.bytes!=null||it.sha!=null||manifest(it.mime)}==true,selected?.role)
            if(declaredKind=="unknown"&&established&&selected!=null){
                // Duration is verified against the actual retrieved or muxed
                // video, not inferred from a title, trailer or minimum length.
                val sourceMember=members.singleOrNull{m->JSONObject(m.metadata).optString("memberKey")==selected.key}
                if(sourceMember!=null){
                    val witness=JSONObject().put("member",sourceMember.id).put("durationSeconds",seconds).put("schema","nexus.video-primary-extent/1")
                    data.put("verifiedPrimaryDurationPending",witness)
                    "original"
                }else "unknown"
            }else if(declaredKind=="unknown"&&r.optBoolean("completeWork"))"original" else declaredKind
        }else "original"
        // Independently discovered editions need positive, direct publisher
        // cut authority. Do not copy identity or censorship state from a
        // related item, arbitrary title, recipe, recommendation or URL token.
        if(complete&&kind=="original"&&members.size==1&&members.single().mime.startsWith("video/")){
            val sourceWitness=data.optJSONObject("publisherMediaEdition")
            val primary=candidates.singleOrNull{it.mime.startsWith("video/")||manifest(it.mime)}
            val exactEntity=entities.filter{entity->subject(entity)?.let{raw->
                AdaptiveProviderUrl.resolve(first.location(),raw)?.let{AdaptiveProviderUrl.sameSelection(first.location(),it)}==true
            }==true&&opt(entity,"identifier")==sourceWitness?.optString("publisherIdentity")&&
                opt(entity,"version")==sourceWitness?.optString("version")}.singleOrNull()
            if(primary!=null&&sourceWitness!=null&&exactEntity!=null){
                // Only the actual selected original source. Parent and child
                // declarations must agree whenever both are present.
                val originalElements=first.select("video").mapNotNull{video->
                    val selected=selectedMediaSource(video)?:return@mapNotNull null
                    val raw=listOf("data-original-url","data-download-url","data-file-url","src")
                        .firstNotNullOfOrNull{selected.attr(it).takeIf(String::isNotBlank)}
                    val locator=raw?.let{AdaptiveProviderUrl.resolve(first.location(),it)}
                    if(locator==primary.locator)listOf(video,selected).distinct()else null
                }.flatten()
                val cuts=(listOfNotNull(opt(exactEntity,"cutIdentifier"),opt(exactEntity,"cutIdentity"))+
                    originalElements.flatMap{listOf(it.attr("data-cut-id"),it.attr("data-cut-identity"))})
                    .map(String::trim).filter(String::isNotBlank).distinct()
                val declarations=(listOfNotNull(opt(exactEntity,"censorship"),opt(exactEntity,"videoEdition"))+
                    originalElements.flatMap{listOf(it.attr("data-censorship"),it.attr("data-edition"))})
                    .map(NexusVideoEditionPolicy::declaration).filter{it!=NexusVideoEditionPolicy.Edition.UNKNOWN}.distinct()
                val cut=cuts.singleOrNull()
                val censorship=declarations.singleOrNull()
                val global=NexusVideoEditionPolicy.comparisonIdentity(sourceWitness.optString("publisherIdentity"),cut)
                if(global!=null&&censorship!=null&&cuts.size<=1){
                    val witness=JSONObject().put("schema","nexus.publisher-video-cut/1")
                        .put("sourceId",source.id).put("landingUrl",declared).put("publisherIdentity",sourceWitness.getString("publisherIdentity"))
                        .put("version",edition).put("member",members.single().id).put("cut",cut?:JSONObject.NULL)
                        .put("censorship",censorship.name)
                    // Optional explicit fixed changed region; its actual
                    // shape and unaffected decoded coverage are checked
                    // again at comparison. No region is inferred here.
                    if(cut!=null)exactEntity.optJSONArray("cutMask")?.let{witness.put("mask",it)}
                    data.put("publisherVideoCut",witness)
                }
            }
        }
        return NexusDownloadObservedCatalogue.annotate(Work(id,source.id,source.module,title,source.id+":"+declared,edition,members,complete,data.toString(),kind,
            required=source.module=="Cosplays"))
    }

    private fun incomplete(source:Source,card:Card):Work{
        val declared=card.url
        val identity=source.id+":"+declared
        val data=JSONObject().put("workUrl",card.url).put("cover",card.cover).put("inventoryState","unresolved")
        val edition=opt(recipe(source),"edition")?:"source-original"
        return Work(digest(source.id+"\n"+declared+"\n"+edition),source.id,source.module,card.title,identity,edition,
            emptyList(),false,data.toString(),"unknown",required=source.module=="Cosplays")
    }
    private fun legacyWork(source:Source,adapter:SourceAdapter,gallery:GalleryRef,stop:()->Boolean):Work{
        active(stop)
        val (meta,files)=adapter.fetchGallery(gallery)
        active(stop)
        require(meta.canonicalUrl==gallery.canonicalUrl&&files.isNotEmpty())
        val edition=opt(recipe(source),"edition")?:"source-original"
        val id=digest(source.id+"\n"+gallery.canonicalUrl+"\n"+edition)
        val seen=hashSetOf<String>()
        val members=files.sortedBy{it.index}.mapNotNull{file->
            if(!seen.add(file.stableId)||!safe(file.referer))return@mapNotNull null
            // The established publisher bridge can identify an intact
            // archive while its actual container is only disclosed by the
            // selected file response. Do not lose that original merely
            // because the share landing URL has no extension.
            val m=mime(file.url,file.mimeHint)?.takeIf{file.kind!=MediaKind.ARCHIVE||kind(it)==MediaKind.ARCHIVE}
                ?:if(file.kind==MediaKind.ARCHIVE)"application/x-archive" else return@mapNotNull null
            // A legacy temporary bridge cannot be persisted as a permanent
            // locator; require the new generic extractor to recover it.
            if(!safe(file.url))return@mapNotNull null
            val candidate=Candidate(file.url,file.stableId,m,file.referer,file.expectedOriginalBytes,null,null,null,null,null)
            val actual=workMember(source,id,meta.title,candidate,file.index)
            actual.copy(method=if(file.kind==MediaKind.ARCHIVE&&file.provider!=null)"publisher-archive" else actual.method,metadata=JSONObject(actual.metadata).apply{
                file.provider?.let{put("publisherArchiveProvider",it)}
                file.archivePassword?.takeIf{file.provider!=null}?.let{put("publisherArchivePassword",it)}
                if(file.archiveVideosOnly)put("archiveVideosOnly",true)
                file.expectedArchivePhotos?.let{put("expectedArchivePhotos",it)}
                file.expectedOriginalWidth?.let{put("width",it)}
                file.expectedOriginalHeight?.let{put("height",it)}
                file.observedTag?.let{put("observedTag",it)}
            }.toString())
        }
        val count=members.count{it.mime.startsWith("video/")}
        val deferredArchive=members.any{kind(it.mime)==MediaKind.ARCHIVE}
        // Discovery has established the exact archive member, not the
        // internal roster. Only permit acquisition to attempt it; final
        // outputs below independently reconcile the announced videos.
        val complete=members.size==files.size&&
            (meta.expectedVideoCount==null||count==meta.expectedVideoCount||deferredArchive&&count<meta.expectedVideoCount)
        val data=JSONObject().put("workUrl",meta.canonicalUrl).put("creator",meta.creator)
            .put("tags",JSONArray(meta.tags)).put("publishedAt",meta.publishedAt)
            .put("publisherPages",JSONArray(meta.pageUrls)).put("photoCount",members.count{it.mime.startsWith("image/")})
            .put("videoCount",count).put("expectedVideoCount",meta.expectedVideoCount).put("declaredRosterComplete",complete)
        return Work(id,source.id,source.module,meta.title,source.id+":"+gallery.canonicalUrl,edition,members,complete,
            data.toString(),required=true)
    }
    private fun legacyPage(context:Context,source:Source,scope:Scope,cursor:String?,query:String?,stop:()->Boolean):Page?{
        if(source.module!="Cosplays"||source.method !in setOf("adaptive","web","gallery","legacy-gallery")||
            opt(recipe(source),"entrySelector")!=null||opt(recipe(source),"memberSelector")!=null)return null
        val entry=registeredEntry(source)
        // Historical removed donor adapters remain retired. A fresh exact
        // source registration uses the ordinary adaptable method instead.
        if(com.azrael.pixivdumpsync.ProviderRetirement.isRetired(entry))return null
        val adapter=AdapterRegistry.forUrl(entry,context)
        if(adapter.source==SourceId.GENERIC||adapter !is PagedGallerySource)return null
        // Existing first-party parser methods are called directly. Never
        // start their service, ledger, scheduler, or publication path.
        val entity=adapter.resolveEntity(entry)
        val root=adapter.listingRoots(entity).singleOrNull()?:return null
        val binding=digest(source.id+"\nlegacy\n"+scope+"\n"+root+"\n"+query.orEmpty())
        val state=cursor?.let{JSONObject(it)}?:JSONObject().put("binding",binding).put("next",root)
            .put("pending",JSONArray()).put("seen",JSONArray())
        require(state.getString("binding")==binding)
        fun restore(row:JSONObject)=GalleryRef(adapter.source,row.getString("id"),entity.stableId,
            row.getString("url"),row.getString("title"),opt(row,"publishedAt"))
        fun retain(row:GalleryRef)=JSONObject().put("url",row.canonicalUrl).put("id",row.stableId)
            .put("title",row.title).put("publishedAt",row.publishedAt)
        NexusDownloadV11CatalogueLedger(context,state){it.getString("id")}.use{ledger->
        // Every pending detail is already ordered in the relational ledger.
        // Do not duplicate a giant finite catalogue page into a second
        // cursor array. Older arrays migrate by retaining their actual
        // pending rows and resuming a detail turn from ledger order.
        var detailTurn=state.optBoolean("detailTurn")||(state.optJSONArray("detailTurns")?.length()?:0)>0
        state.remove("detailTurns")
        val address=opt(state,"next")
        var blocked=false
        val selectedDetail=if(detailTurn)ledger.firstPending() else null
        detailTurn=false
        val batch=if(selectedDetail!=null){
            listOf(restore(selectedDetail))
        }else if(address!=null){
            val listing=GalleryListing.read(adapter,entity,root,address)
            val signature=digest(listing.rows.map{it.stableId}.distinct().sorted().joinToString("\n"))
            val pageKey=digest(address)
            if(ledger.has("visitedPages",pageKey)){blocked=true;emptyList()}
            else{
                for(row in listing.rows){
                    val old=ledger.pending(row.stableId)
                    if(old!=null&&restore(old).canonicalUrl!=row.canonicalUrl){blocked=true;continue}
                    if(!ledger.has("resolvedCards",digest(row.stableId+"\n"+row.canonicalUrl))&&old==null)
                        ledger.enqueue(row.stableId,retain(row))
                }
                // A legitimate overlapping membership roster is not a
                // repeated publisher page. Only the exact cursor cycles,
                // conflicts or unresolved continuation block coverage.
                blocked=blocked||listing.blocked||listing.next?.let{ledger.has("visitedPages",digest(it))||it==address}==true
                if(!blocked){ledger.remember("seen",signature);ledger.remember("visitedPages",pageKey);state.put("next",listing.next?:JSONObject.NULL)}
                val registered=scope!=Scope.SEARCH&&NexusDownloadV11Store(context).use{it.source(source.id,source.module)?.enabled==true}
                if(registered){detailTurn=ledger.pendingCount>0;emptyList()}else{
                    val preferred=listing.rows.map(GalleryRef::stableId).toSet()
                    preferred.mapNotNull{ledger.pendingDue(it)?.let(::restore)}+
                        listOfNotNull(ledger.firstPending(preferred)?.let(::restore))
                }
            }
        }else listOfNotNull(ledger.firstPending()?.let(::restore))
        val works=batch.map{row->
            active(stop)
            val work=try{legacyWork(source,adapter,row,stop)}catch(e:Exception){active(stop);incomplete(source,Card(row.canonicalUrl,row.title,row.stableId))}
            if(!work.completeInventory)ledger.enqueue(row.stableId,retain(row),moveToTail=true,availableAt=System.currentTimeMillis()+60_000L)
            else{ledger.removePending(row.stableId);ledger.remember("resolvedCards",digest(row.stableId+"\n"+row.canonicalUrl))}
            work
        }
        state.put("detailTurn",detailTurn)
        val delta=ledger.finish()
        val complete=opt(state,"next")==null&&ledger.pendingCount==0L&&!blocked
        return Page(works.filter{scope!=Scope.SEARCH||matchQuery(it,query)},if(complete)null else state.toString(),complete,listOf(delta),if(complete)state.toString()else null)
        }
    }

    internal fun sectionUrls(source:Source):List<String>{
        val values=meta(source).optJSONArray("entryUrls")
        val registered=(0 until (values?.length()?:0)).map{values!!.getString(it)}
        return (listOf(registeredEntry(source))+registered.map{raw->
            stable(source.url,raw)?.takeIf{samePublisher(source.url,it)}
                ?:throw IOException("Registered catalogue section is outside the verified publisher")
        }).distinct()
    }

    /** One website entry can expose several explicitly registered
     * sections. Keep independent continuation and completion per section
     * without creating another subscription, queue or work identity. */
    override fun discover(context:Context,source:Source,scope:Scope,cursor:String?,query:String?,stop:()->Boolean):Page{
        val info=meta(source)
        val explicit=query?.let{AdaptiveProviderUrl.parse(it)}!=null&&scope==Scope.OBJECTIVE
        val sections=sectionUrls(source)
        val outer=cursor?.let{JSONObject(it)}?.takeIf{it.optString("schema")=="nexus-web-sections/1"}
        // Historical terminal evidence must also survive the single-section
        // case so adding a second exact section does not rescan the first.
        if(explicit||info.optBoolean("transient")||scope!=Scope.HISTORY&&sections.size==1&&outer==null)
            return discoverSection(context,source,scope,cursor,query,stop)
        val state=outer?:JSONObject().put("schema","nexus-web-sections/1").put("binding",digest(source.id+"\n"+scope+"\n"+query.orEmpty()))
            .put("sections",JSONObject()).put("lastSection",JSONObject.NULL)
        require(state.getString("binding")==digest(source.id+"\n"+scope+"\n"+query.orEmpty())){"Section continuation belongs to another request"}
        val progress=state.getJSONObject("sections")
        // Drop proofs for sections no longer registered; a later addition
        // must not inherit a stale proof for a removed section.
        progress.keys().asSequence().filter{it !in sections}.toList().forEach{progress.remove(it)}
        // A pre-upgrade cursor belongs to the original registered section.
        if(outer==null&&cursor!=null)progress.put(sections.first(),JSONObject().put("cursor",cursor).put("complete",false))
        val prior=state.optString("lastSection")
        val ordered=if(prior in sections){
            val next=sections.indexOf(prior)+1
            sections.drop(next)+sections.take(next)
        }else sections
        val section=ordered.firstOrNull{progress.optJSONObject(it)?.optBoolean("complete")!=true}
            ?:return Page(emptyList(),state.toString().takeIf{scope==Scope.HISTORY},true)
        val continuation=progress.optJSONObject(section)?.let{opt(it,"cursor")}
        val scoped=source.copy(metadata=JSONObject(source.metadata).apply{remove("entryUrls");put("entryUrl",section)}.toString())
        val page=discoverSection(context,scoped,scope,continuation,query,stop)
        progress.put(section,JSONObject().put("cursor",page.nextCursor?:page.resumeEvidence?:JSONObject.NULL).put("complete",page.complete))
        state.put("lastSection",section)
        val complete=sections.all{progress.optJSONObject(it)?.optBoolean("complete")==true}
        return Page(page.works,if(complete&&scope!=Scope.HISTORY)null else state.toString(),complete,page.ledger,
            if(complete)state.toString()else null)
    }

    private fun discoverSection(context:Context,source:Source,scope:Scope,cursor:String?,query:String?,stop:()->Boolean):Page{
        active(stop)
        require(AdaptiveProviderUrl.parse(source.url)!=null&&safe(source.url)){"Public HTTPS website required"}
        val selectedUrl=query?.let{AdaptiveProviderUrl.parse(it)?.toString()}?.takeIf{samePublisher(source.url,it)&&safe(it)}
        val exactSelection=selectedUrl?.takeIf{scope==Scope.OBJECTIVE||AdaptiveProviderUrl.sameSelection(source.url,it)}
            ?:if(meta(source).optBoolean("transient")&&!meta(source).optBoolean("searchProbe"))source.url else null
        if(exactSelection==null)legacyPage(context,source,scope,cursor,query,stop)?.let{return it}
        val r=recipe(source)
        val recipes=NexusDownloadV11RecipeMemory.Session(context,source,registeredEntry(source))
        val encoded=query?.let{URLEncoder.encode(it,"UTF-8")}
        val objective=exactSelection
        val publicProbe=scope==Scope.SEARCH&&meta(source).optBoolean("searchProbe")
        // A public-index hit is an observed publisher locator, not a
        // request to replace it with a publisher-wide learned search or
        // history endpoint. Registered-site searches still use those
        // methods independently.
        val search=if(scope==Scope.SEARCH&&encoded!=null)opt(r,"searchTemplate")?.takeIf{"{query}" in it}
            ?.replace("{query}",encoded)?.let{stable(source.url,it)} else null
        val historicalRoot=objective?:search?:stable(source.url,if(scope==Scope.RELEASES)opt(r,"releaseUrl") else opt(r,"historyUrl"))?:registeredEntry(source)
        val root=if(publicProbe&&objective==null)registeredEntry(source)else historicalRoot
        require(samePublisher(source.url,root)){"Search or release discovery left the registered website"}
        val binding=digest(source.id+"\n"+scope+"\n"+root+"\n"+query.orEmpty())
        val retained=cursor?.let{JSONObject(it)}?.takeUnless{old->
            // A prior public probe may have persisted the wrong
            // publisher-wide cursor. Rebase only that exact obsolete proof;
            // current results and all registered history remain intact.
            publicProbe&&historicalRoot!=root&&old.optString("binding")==digest(source.id+"\n"+scope+"\n"+historicalRoot+"\n"+query.orEmpty())
        }
        if(retained!=null)require(retained.getString("binding")==binding){"Catalogue continuation belongs to another request"}
        val state=retained?:JSONObject().put("binding",binding).put("next",root).put("seen",JSONArray()).put("pending",JSONArray())
        val pagination=NexusDownloadV11CataloguePagination(root,opt(state,"publisherCursorKey"))
        fun restoreCard(row:JSONObject)=Card(row.getString("url"),row.getString("title"),opt(row,"id"),opt(row,"cover"))
        fun cardJson(card:Card)=JSONObject().put("url",card.url).put("title",card.title).put("id",card.id).put("cover",card.cover)
        NexusDownloadV11CatalogueLedger(context,state){it.getString("url")}.use{ledger->
        var declaredTotal=state.optLong("declaredTotal",-1L).takeIf{it>=0}
        var totalConflict=state.optBoolean("totalConflict")
        val workRows=linkedMapOf<String,Work>()
        var listingBlocked=false
        // The listing and its observed card roster are one durable
        // discovery page; detail verification is a subsequent independent
        // cursor turn. A large history no longer has to resolve every card
        // before any of the publisher's pagination progress can be saved.
        // Every pending detail is already ordered in the relational ledger.
        // Do not duplicate a giant finite catalogue page into a second
        // cursor array. Older arrays migrate by retaining their actual
        // pending rows and resuming a detail turn from ledger order.
        var detailTurn=state.optBoolean("detailTurn")||(state.optJSONArray("detailTurns")?.length()?:0)>0
        state.remove("detailTurns")
        fun inspectCard(card:Card){
            active(stop)
            val observed=try{inspect(context,source,card,r,recipes,stop)}catch(e:Exception){active(stop);incomplete(source,card)}
            val work=if(publicProbe&&query!=null){
                val facts=JSONObject(observed.metadata)
                if(NexusDownloadCreatorProfileEvidence.attach(query,state.optJSONObject("publisherProfileEvidence"),facts))
                    observed.copy(metadata=facts.toString()) else observed
            }else observed
            workRows[work.id]=work
            // Paid-only is an observed access disposition, not a missing
            // original or complete inventory. Do not retry it forever;
            // subsequent refresh can observe a change in availability.
            if(work.completeInventory||work.kind=="paid-only"){ledger.removePending(card.url);ledger.remember("resolvedCards",digest(card.url))}
            else ledger.enqueue(card.url,cardJson(card),moveToTail=true,availableAt=System.currentTimeMillis()+60_000L)
        }
        val address=opt(state,"next")
        val selectedDetail=if(detailTurn)ledger.firstPending() else null
        detailTurn=false
        if(selectedDetail!=null){
            inspectCard(restoreCard(selectedDetail))
        }else if(address!=null){
            require(samePublisher(source.url,address)&&safe(address)&&pagination.admitsCurrent(address)){
                "Catalogue continuation no longer belongs to the registered selection"
            }
            val sourceFormat=meta(source).optString("bookFormat")
            val proseDirect=if(source.module=="Books"&&sourceFormat!="illustrated")
                NexusDownloadV11WrittenProse.fromName(pathLeaf(address))?.takeIf{mime->
                    // Literal FB2 or clear legacy MOBI/AZW locators are
                    // distinct written package candidates; actual format
                    // and clear header/root preflight still gate retrieval.
                    // Generic XML/HTML and KF8/AZW3 are not inferred.
                    mime in setOf(NexusDownloadV11WrittenProse.FB2,NexusDownloadV11WrittenProse.MOBI)||
                        sourceFormat=="written"&&mime in setOf(NexusDownloadV11WrittenProse.DOCX,NexusDownloadV11WrittenProse.ODT)
                } else null
            val direct=proseDirect?:mime(address)
            if(direct!=null&&address==root){
                val title=pathLeaf(address).substringBeforeLast('.').ifBlank{source.title}
                val edition=opt(r,"edition")?:"source-original"
                val id=digest(source.id+"\n"+address+"\n"+edition)
                val member=workMember(source,id,title,Candidate(address,address,direct,address,null,null,null,"original",null,null),0)
                val work=Work(id,source.id,source.module,title,source.id+":"+address,edition,listOf(member),true,
                    JSONObject().put("workUrl",address).apply{if(proseDirect!=null)put("bookFormat","written")}.toString(),"original",required=source.module=="Cosplays")
                return Page(listOf(work).filter{scope!=Scope.SEARCH||exactSelection!=null||matchQuery(it,query)||
                    meta(source).optBoolean("searchProbe")&&query!=null&&
                    NexusDownloadSearchRelevance.publisherBoundWork(query,source.title,address,work.title,JSONObject(work.metadata),work.members.map{it.url})},null,true)
            }
            // The streaming fallback is deliberately restricted to ordinary
            // registered generic sections without a learned/custom selector.
            // One-off and complex work inspection retain the exact DOM path.
            val canStream=exactSelection==null&&source.module!="Unassigned"&&scope in setOf(Scope.HISTORY,Scope.RELEASES)&&
                opt(r,"entrySelector")==null&&opt(r,"nextSelector")==null&&recipes.candidates().none{it.listingSelector!=null}&&
                NexusDownloadV11Store(context).use{it.source(source.id,source.module)?.enabled==true}
            val ready:(Document)->Boolean={observed->
                if(exactSelection!=null)selectedMembers(observed,source,r).isNotEmpty()
                else cards(observed,source,r).isNotEmpty()||selectedMembers(observed,source,r).isNotEmpty()||
                    NexusDownloadV11CatalogueEvidence.observe(observed).exactEmpty||
                    NexusDownloadV11Rendered.positiveEvidence(observed)
            }
            var streamed=if(canStream&&opt(state,"streamedAddress")==address)
                NexusDownloadV11LargeCatalogue.retained(context,binding,address) else null
            // An exhausted unresolved snapshot may be renewed later, rather
            // than refetched for every detail turn or marked empty.
            if(streamed!=null&&state.optBoolean("streamedExhausted")&&
                System.currentTimeMillis()-streamed.getLong("capturedAt")>=300_000L)streamed=null
            val observedPage=if(streamed!=null)null else try{
                if(canStream)page(context,source,address,stop,ready){file,charset,actual->
                    NexusDownloadV11LargeCatalogue.capture(context,binding,address,file,charset,actual,stop)
                }else page(context,source,address,stop,ready)
            }catch(c:NexusDownloadV11LargeCatalogue.Captured){streamed=c.receipt;null}
            if(streamed!=null){
                val receipt=checkNotNull(streamed)
                val sameSnapshot=opt(state,"streamedAddress")==address&&
                    opt(state,"streamedToken")==receipt.getString("token")&&state.optLong("streamedStamp")==receipt.getLong("stamp")&&
                    state.optLong("streamedBytes")==receipt.getLong("bytes")
                val offset=if(sameSnapshot)state.optLong("streamedOffset",0L)else 0L
                val slice=NexusDownloadV11LargeCatalogue.slice(context,binding,receipt,offset,stop)
                for(row in slice.rows){
                    val card=restoreCard(row);val key=digest(card.url)
                    if(!ledger.has("resolvedCards",key)&&!ledger.has("pending",card.url))ledger.enqueue(card.url,cardJson(card))
                    ledger.remember("observedWorks",key)
                }
                state.put("streamedAddress",address).put("streamedToken",receipt.getString("token")).put("streamedStamp",receipt.getLong("stamp"))
                    .put("streamedBytes",receipt.getLong("bytes")).put("streamedOffset",slice.offset)
                    .put("streamedExhausted",slice.end)
                if(slice.end){
                    val observedNext=opt(receipt,"next")
                    val opaque=observedNext?.takeUnless{pagination.knownSuccessor(address,it)}?.let{pagination.observedKey(address,it)}
                    val following=observedNext?.takeIf{samePublisher(source.url,it)&&safe(it)&&
                        (pagination.knownSuccessor(address,it)||opaque!=null)&&!ledger.has("visitedPages",digest(it))&&it!=address}
                    // Unsupported structured/script content was not examined
                    // as a complete roster: its absence never closes history.
                    val uncertain=receipt.optBoolean("uncertain")||receipt.optBoolean("conflicting")
                    if(uncertain)state.put("streamedUnqualified",true)
                    if(receipt.optBoolean("conflicting"))totalConflict=true
                    val wholeCount=!totalConflict&&declaredTotal!=null&&ledger.observedCount==declaredTotal
                    val terminal=receipt.optBoolean("terminal")&&!totalConflict&&(!state.optBoolean("streamedUnqualified")||wholeCount)
                    if(!receipt.optBoolean("conflicting")&&(following!=null||observedNext==null&&terminal)){
                        ledger.remember("visitedPages",digest(address))
                        state.put("next",following?:JSONObject.NULL)
                        if(following!=null&&opaque!=null)state.put("publisherCursorKey",opaque)
                        for(key in listOf("streamedAddress","streamedToken","streamedStamp","streamedBytes","streamedOffset","streamedExhausted"))state.remove(key)
                    }else listingBlocked=true
                }
                state.put("detailTurn",ledger.pendingCount>0).put("declaredTotal",declaredTotal?:JSONObject.NULL).put("totalConflict",totalConflict)
                val delta=ledger.finish()
                val complete=opt(state,"next")==null&&ledger.pendingCount==0L&&!listingBlocked
                return Page(emptyList(),if(complete)null else state.toString(),complete,listOf(delta),if(complete)state.toString()else null)
            }
            val exactDocument=checkNotNull(observedPage)
            for(key in listOf("streamedAddress","streamedToken","streamedStamp","streamedBytes","streamedOffset","streamedExhausted"))state.remove(key)
            val doc=if(exactSelection==null&&opt(r,"nextSelector")==null)improvePagination(context,source,exactDocument,r,true,stop,pagination)else exactDocument
            if(publicProbe&&address==root){
                val witness=NexusDownloadCreatorProfileEvidence.observe(doc,root,structured(doc))
                if(witness==null)state.remove("publisherProfileEvidence") else state.put("publisherProfileEvidence",witness)
            }
            var found=if(exactSelection!=null)listOf(Card(address,doc.title().ifBlank{source.title})) else cards(doc,source,r)
            if(exactSelection==null&&publicProbe&&address==root&&
                selectedSearchPublication(doc,source,r)){
                val title=subjects(doc).firstNotNullOfOrNull{opt(it,"name")}?:doc.title().ifBlank{source.title}
                found=(listOf(Card(address,title))+found).distinctBy(Card::url)
            }
            var learnedNext:AdaptiveProviderEngine.Continuation?=if(exactSelection!=null)AdaptiveProviderEngine.Continuation(explicitEnd=true) else null
            if(found.isEmpty()&&selectedMembers(doc,source,r).isNotEmpty()){
                // A selected media page is one work, not a subscription.
                found=listOf(Card(address,doc.title().ifBlank{source.title}))
                learnedNext=AdaptiveProviderEngine.Continuation(explicitEnd=true)
            }else if(found.isEmpty()&&NexusDownloadV11CatalogueEvidence.observe(doc).exactEmpty){
                learnedNext=AdaptiveProviderEngine.Continuation(explicitEnd=true)
            }else if(found.isEmpty()){
                // Reuse the established adaptive parser/verification
                // mechanism as an inspection method, not its old DB/queue.
                val adaptive=try{
                    AdaptiveProviderEngine(AdaptiveProbePass(transport(context,source,stop),{!stop()}),null,{samePublisher(source.url,it)})
                        .useCatalogueContinuation{page->observedContinuation(page,source,true,pagination)}
                        .catalog(address,recipes.candidates(),continuation=address!=root)
                }catch(e:Exception){active(stop);throw IOException("Publisher catalogue structure could not be established",e)}
                active(stop);recipes.catalogue(adaptive)
                found=adaptive.entries.map{Card(it.url,it.title,cover=it.preview?.takeIf(::safe))}
                learnedNext=AdaptiveProviderEngine.Continuation(adaptive.next,adaptive.continuationBlocked,adaptive.explicitEnd)
            }
            // A single generic bookmark does not establish coverage of a
            // learned section. Supplement it with the section's independently
            // sampled listing, and resolve every added card through ordinary
            // work inspection before it can be acquired.
            if(exactSelection==null&&found.isNotEmpty()&&learnedNext==null){
                val genericNext=opt(r,"nextSelector")?.let{selector->
                    val links=doc.select(selector).mapNotNull{stable(doc.location(),it.attr("href"))}.distinct()
                    if(links.size>1)AdaptiveProviderEngine.Continuation(blocked=true)
                    else AdaptiveProviderEngine.Continuation(links.singleOrNull(),explicitEnd=links.isEmpty()&&r.optBoolean("completeHistory"))
                }?:observedContinuation(doc,source,true,pagination)
                val count=declaredCatalogueCounts(doc).singleOrNull()?:declaredTotal
                val additional=supplement(context,source,address,root,doc,found,recipes,count,ledger.observedCount,{ledger.has("observedWorks",it)},genericNext,stop,pagination)
                if(additional!=null){
                    val learned=additional.catalog
                    if(learned!=null){
                        found=(found+learned.entries.filter{safe(it.url)&&samePublisher(source.url,it.url)}.map{
                            Card(it.url,it.title,cover=it.preview?.takeIf(::safe))
                        }).distinctBy(Card::url)
                        learnedNext=NexusDownloadV11CatalogueCoverage.reconcileCatalogue(genericNext,
                            AdaptiveProviderEngine.Continuation(learned.next,learned.continuationBlocked,learned.explicitEnd))
                    }
                    if(additional.unresolved)learnedNext=AdaptiveProviderEngine.Continuation(blocked=true)
                }
            }
            var scrollCounts=emptySet<Long>()
            var scrollConflict=false;var scrollUsed=false
            val initialNext=learnedNext?:opt(r,"nextSelector")?.let{selector->
                val links=doc.select(selector).mapNotNull{stable(doc.location(),it.attr("href"))}.distinct()
                if(links.size>1)AdaptiveProviderEngine.Continuation(blocked=true)else AdaptiveProviderEngine.Continuation(links.singleOrNull())
            }?:observedContinuation(doc,source,true,pagination)
            val scrollPending=opt(state,"scrollAddress")==address
            if(exactSelection==null&&source.module!="Unassigned"&&initialNext.address==null&&
                (scrollPending||found.any{!AdaptiveProviderUrl.sameSelection(address,it.url)}&&NexusDownloadV11Rendered.scrollRequested(doc))){
                scrollUsed=true
                val learned=AdaptiveProviderEngine(transport(context,source,stop),null,{samePublisher(source.url,it)})
                val observed=NexusDownloadV11ScrollCatalogue.observe(context,source,address,doc,found,ledger.observedCount,if(scrollPending)state.optLong("scrollTop",0L)else 0L,
                    {ledger.observed(it)},{digest(it.url)},
                    extract={visible->(cards(visible,source,r)+learned.observedCards(visible,recipes.candidates()).map{
                        Card(it.url,it.title,cover=it.preview?.takeIf(::safe))
                    }).distinctBy(Card::url)},next={visible->observedContinuation(visible,source,true,pagination)},
                    counts=::declaredCatalogueCounts,stop=stop,resumeRoot=if(scrollPending)opt(state,"scrollRoot") else null)
                found=observed.rows
                learnedNext=observed.continuation
                scrollCounts=observed.counts;scrollConflict=observed.contradictory
                if(observed.continuation.blocked){
                    state.put("scrollAddress",address)
                    observed.viewport?.let{
                        val retainedRoot=opt(state,"scrollRoot")?:"document"
                        val previousTop=if(retainedRoot==it.root)state.optLong("scrollTop",0L)else 0L
                        state.put("scrollRoot",it.root).put("scrollTop",maxOf(previousTop,it.top)).put("scrollExtent",it.extent)
                    }
                }else{state.remove("scrollAddress");state.remove("scrollRoot");state.remove("scrollTop");state.remove("scrollExtent")}
            }
            val signature=digest(found.map{it.url}.distinct().sorted().joinToString("\n"))
            val pageKey=digest(address)
            val repeatedPage=ledger.has("visitedPages",pageKey)
            val observedCounts=if(scrollUsed)scrollCounts else declaredCatalogueCounts(doc)
            if(observedCounts.size>1||scrollConflict||NexusDownloadV11CatalogueEvidence.observe(doc).contradictory)totalConflict=true
            else observedCounts.singleOrNull()?.let{total->
                if(declaredTotal!=null&&declaredTotal!=total)totalConflict=true else declaredTotal=total
            }
            if(repeatedPage){
                listingBlocked=true
            }else{
                for(card in found){
                    val workKey=digest(card.url)
                    if(!ledger.has("resolvedCards",workKey)&&!ledger.has("pending",card.url))ledger.enqueue(card.url,cardJson(card))
                    ledger.remember("observedWorks",workKey)
                }
                val next=learnedNext?:opt(r,"nextSelector")?.let{selector->
                    val links=doc.select(selector).mapNotNull{stable(doc.location(),it.attr("href"))}.distinct()
                    if(links.size>1)AdaptiveProviderEngine.Continuation(blocked=true)
                    else AdaptiveProviderEngine.Continuation(links.singleOrNull(),explicitEnd=links.isEmpty()&&r.optBoolean("completeHistory"))
                }?:observedContinuation(doc,source,true,pagination)
                listingBlocked=next.blocked
                val opaqueKey=next.address?.takeUnless{pagination.knownSuccessor(address,it)}?.let{target->pagination.observedKey(address,target)}?.takeIf{
                    // A legacy explicit selector is not evidence that an
                    // unknown key is a pagination parameter. Ordinary
                    // observed/learned continuations already checked the
                    // actual declaration in their exact document.
                    opt(r,"nextSelector")==null
                }
                val following=next.address?.takeIf{samePublisher(source.url,it)&&safe(it)&&
                    (pagination.knownSuccessor(address,it)||opaqueKey!=null)}
                if(next.address!=null&&(following==null||ledger.has("visitedPages",digest(following))||following==address))listingBlocked=true
                // A missing Next link alone is not proof of an exhaustive
                // history. A complete item count, publisher's explicit end,
                // trusted complete-history recipe or explicitly selected
                // work provides that authority. Release/search snapshots
                // may end, but never certify autonomous historical coverage.
                val completeCount=!totalConflict&&declaredTotal!=null&&ledger.observedCount==declaredTotal
                val terminal=exactSelection!=null||next.explicitEnd||completeCount||r.optBoolean("completeHistory")||
                    scope!=Scope.HISTORY
                if(following==null&&!terminal)listingBlocked=true
                if(scope==Scope.HISTORY&&exactSelection==null&&following==null&&
                    (totalConflict||declaredTotal!=null&&ledger.observedCount!=declaredTotal||state.optBoolean("streamedUnqualified")&&!completeCount))listingBlocked=true
                if(!listingBlocked){
                    ledger.remember("visitedPages",pageKey)
                    ledger.remember("seen",signature)
                    state.put("next",following?:JSONObject.NULL)
                    state.remove("scrollAddress");state.remove("scrollRoot");state.remove("scrollTop");state.remove("scrollExtent")
                    if(following!=null&&opaqueKey!=null)state.put("publisherCursorKey",opaqueKey)
                }
            }
            if(listingBlocked){
                state.put("next",address)
            }
            // A finite observed page can be consumed concurrently with other
            // websites. Detail failures stay pending rather than preventing
            // subsequent listing pages from being recorded.
            val registered=exactSelection==null&&source.module!="Unassigned"&&scope!=Scope.SEARCH&&
                NexusDownloadV11Store(context).use{it.source(source.id,source.module)?.enabled==true}
            if(registered){
                // Commit all actual listing rows before any slow detail
                // reads. Alternate bounded detail turns and publisher pages
                // without storing or walking the complete pending array.
                detailTurn=ledger.pendingCount>0
            }else{
                // A paste/one-off/probe or interactive search requires an
                // immediate result window; preserve its existing semantics.
                val preferred=found.map{it.url}.toSet()
                val assess=preferred.mapNotNull{ledger.pendingDue(it)?.let(::restoreCard)}
                val older=ledger.firstPending(preferred)?.let(::restoreCard)
                (assess+listOfNotNull(older)).forEach(::inspectCard)
            }
        }else{
            // After a complete listing pass, reattempt a retained unresolved
            // selection. Move it to the tail so one bad host cannot starve
            // another work on that registered site.
            ledger.firstPending()?.let(::restoreCard)?.let(::inspectCard)
        }
        state.put("detailTurn",detailTurn)
            .put("declaredTotal",declaredTotal?:JSONObject.NULL).put("totalConflict",totalConflict)
        val delta=ledger.finish()
        val complete=opt(state,"next")==null&&ledger.pendingCount==0L&&!listingBlocked
        return Page(workRows.values.filter{scope!=Scope.SEARCH||exactSelection!=null||matchQuery(it,query)||
            publicProbe&&query!=null&&NexusDownloadSearchRelevance.publisherBoundWork(query,source.title,root,it.title,JSONObject(it.metadata),it.members.map{member->member.url})},
            if(complete)null else state.toString(),complete,listOf(delta),if(complete)state.toString()else null)
        }
    }

    /** Specialist complete inventory may resolve an initially pending
     * generic landing page (e.g. book chapters). Remove only those exact
     * URLs; leave all other pending work and listing history intact. */
    internal fun acceptSpecialistCompletion(page:Page,completedUrls:Set<String>):Page{
        if(completedUrls.isEmpty()||page.nextCursor==null)return page
        val state=runCatching{JSONObject(page.nextCursor)}.getOrNull()?:return page
        if(state.optString("schema")=="nexus-web-sections/1"){
            val progress=state.optJSONObject("sections")?:return page
            val selected=opt(state,"lastSection")?:return page
            val entry=progress.optJSONObject(selected)?:return page
            val selectedCursor=opt(entry,"cursor")?:return page
            val updated=acceptSpecialistCompletion(Page(page.works,selectedCursor,false,page.ledger),completedUrls)
            if(updated.nextCursor==selectedCursor)return page
            entry.put("cursor",updated.nextCursor?:updated.resumeEvidence?:JSONObject.NULL).put("complete",updated.complete)
            // We cannot independently infer whether the complete current
            // source roster has additional unvisited sections. The next
            // ordinary discovery pass will close the wrapper when all end.
            return page.copy(nextCursor=state.toString(),complete=false,ledger=updated.ledger)
        }
        val epoch=state.optString("ledgerEpoch")
        if(epoch.isNotBlank()){
            val delta=page.ledger.singleOrNull{it.epoch==epoch}?:return page
            val completed=delta.rows.filter{it.kind=="pending"&&it.key in completedUrls}
            if(completed.isEmpty())return page
            val completedKeys=completed.map{it.key}.toSet()
            val updated=delta.copy(rows=delta.rows.filterNot{it.kind=="pending"&&it.key in completedKeys}+
                completed.map{NexusDownloadV11Contract.LedgerRow("resolvedCards",digest(it.key))},
                removed=delta.removed+completed.map{NexusDownloadV11Contract.LedgerKey("pending",it.key)})
            val count=state.getLong("pendingCount")-completed.size
            require(count>=0)
            state.put("pendingCount",count)
            val turns=state.optJSONArray("detailTurns")?:JSONArray()
            state.put("detailTurns",JSONArray((0 until turns.length()).map(turns::getString).filterNot{it in completedKeys}))
            val complete=opt(state,"next")==null&&count==0L
            return page.copy(nextCursor=if(complete)null else state.toString(),complete=complete,
                ledger=page.ledger.map{if(it.epoch==epoch)updated else it},resumeEvidence=if(complete)state.toString()else null)
        }
        if(!state.has("pending")||!state.has("binding"))return page
        val rows=state.getJSONArray("pending")
        val entries=(0 until rows.length()).map(rows::getJSONObject)
        val pending=JSONArray(entries.filter{it.getString("url") !in completedUrls})
        val resolved=state.optJSONArray("resolvedCards")?.let{values->
            (0 until values.length()).map{values.getString(it)}.toMutableSet()
        }?:linkedSetOf<String>()
        entries.filter{it.getString("url") in completedUrls}.forEach{resolved.add(digest(it.getString("url")))}
        state.put("resolvedCards",JSONArray(resolved.toList())).put("pending",pending)
        val complete=opt(state,"next")==null&&pending.length()==0
        return page.copy(nextCursor=if(complete)null else state.toString(),complete=complete,resumeEvidence=if(complete)state.toString()else null)
    }

    /** A generic attachment roster can be physically complete while its
     * receiving specialist finds a missing book-volume, incompatible game
     * dependency or unresolved recording identity. Keep its exact observed
     * card pending instead of losing it at the end of source history. */
    internal fun reopenSpecialistFailures(page:Page,failed:List<Work>):Page{
        if(failed.isEmpty())return page
        val cursor=page.nextCursor?:page.resumeEvidence?:return page.copy(complete=false)
        val state=runCatching{JSONObject(cursor)}.getOrNull()?:return page.copy(complete=false)
        if(state.optString("schema")=="nexus-web-sections/1"){
            val sections=state.optJSONObject("sections")?:return page.copy(complete=false)
            val chosen=opt(state,"lastSection")?:return page.copy(complete=false)
            val entry=sections.optJSONObject(chosen)?:return page.copy(complete=false)
            val child=opt(entry,"cursor")?:return page.copy(complete=false)
            val reopened=reopenSpecialistFailures(Page(page.works,child,false,page.ledger),failed)
            entry.put("cursor",reopened.nextCursor?:child).put("complete",false)
            return page.copy(nextCursor=state.toString(),complete=false,ledger=reopened.ledger,resumeEvidence=null)
        }
        val epoch=state.optString("ledgerEpoch")
        val delta=page.ledger.singleOrNull{it.epoch==epoch}?:return page.copy(complete=false)
        val rows=delta.rows.toMutableList()
        val removed=delta.removed.toMutableSet()
        var pending=state.getLong("pendingCount")
        var seq=state.getLong("ledgerSequence")
        for(work in failed){
            val data=JSONObject(work.metadata)
            val url=data.optString("catalogueLocator").ifBlank{data.optString("workUrl")}
            if(!safe(url))continue
            val resolved=digest(url)
            val found=rows.indexOfFirst{it.kind=="resolvedCards"&&it.key==resolved}
            if(found<0)continue
            rows.removeAt(found);removed+=NexusDownloadV11Contract.LedgerKey("resolvedCards",resolved)
            removed.remove(NexusDownloadV11Contract.LedgerKey("pending",url))
            val card=JSONObject().put("url",url).put("title",work.title)
                .put("id",data.optString("catalogueIdentity")).put("cover",data.optString("cover"))
            seq=Math.addExact(seq,1L);pending=Math.addExact(pending,1L)
            rows+=NexusDownloadV11Contract.LedgerRow("pending",url,card.toString(),seq,System.currentTimeMillis()+60_000L)
        }
        state.put("ledgerSequence",seq).put("pendingCount",pending)
        val changed=delta.copy(rows=rows,removed=removed.toList())
        return page.copy(nextCursor=state.toString(),complete=false,
            ledger=page.ledger.map{if(it.epoch==epoch)changed else it},resumeEvidence=null)
    }

    /** A refreshed locator is not a new member selection. Preserve every
     * existing positive publisher fact, distinguish original media from
     * alternate encodings, and require independently exact equality before
     * replacing a failed formerly permanent locator. A signed URL by
     * itself is deliberately never persisted or used as an identity. */
    internal fun refreshedCandidate(member:Member,candidates:List<Candidate>,sameContent:Boolean):Candidate?{
        val data=JSONObject(member.metadata)
        val key=opt(data,"memberKey")
        val digestAuthority=GalleryV11RangePolicy.digest(member.sha256)
        if(member.sha256!=null&&digestAuthority==null)return null
        val extentAuthority=member.bytes?.takeIf{it>0}
        val resource=opt(data,"resourceIdentity")
        val version=opt(data,"version")
        val exactDigest:(Candidate)->Boolean={c->digestAuthority!=null&&extentAuthority!=null&&
            GalleryV11RangePolicy.digest(c.sha)==digestAuthority&&c.bytes==extentAuthority}
        val exactVersion:(Candidate)->Boolean={c->resource!=null&&version!=null&&
            c.resourceIdentity==resource&&c.version==version}
        val acceptable=candidates.filter{c->
            val kindMatches=if(member.method=="segment-video")manifest(c.mime)else c.mime==member.mime
            val formatMatches=kindMatches&&c.browserBlob==null&&AdaptiveProviderUrl.parse(c.locator)!=null
            formatMatches&&(member.sha256==null||GalleryV11RangePolicy.digest(c.sha)==digestAuthority)&&
                (extentAuthority==null||c.bytes==null&&!sameContent||c.bytes==extentAuthority)&&
                (resource==null||c.resourceIdentity==resource)&&(version==null||c.version==version)&&
                (opt(data,"publisherRelativePath")==null||c.relativePath==opt(data,"publisherRelativePath"))&&
                (opt(data,"role")==null||c.role==opt(data,"role"))&&
                (opt(data,"language")==null||c.language==opt(data,"language"))&&
                (data.optInt("width",0)<=0||c.width==null||c.width==data.optInt("width"))&&
                (data.optInt("height",0)<=0||c.height==null||c.height==data.optInt("height"))
        }
        val exact=acceptable.filter{exactDigest(it)||exactVersion(it)}
        // A named slot is sufficient for the ordinary current transient
        // member, but not proof that a formerly different permanent URL
        // denotes these same bytes. A digest/version can recover an
        // alternate slot whose transient signed URL changed its old key.
        if(!sameContent){
            val named=acceptable.filter{key!=null&&it.key==key}
            if(named.size==1)return named.single()
            if(named.size>1)return null
        }
        val matchingKey=exact.filter{key!=null&&it.key==key}
        return matchingKey.singleOrNull()?:exact.singleOrNull()
    }
    private data class SelectedLocator(val address:String,val exactBytes:Boolean=false)
    private fun refreshedLocator(context:Context,source:Source,member:Member,stop:()->Boolean,sameContent:Boolean):SelectedLocator{
        val data=JSONObject(member.metadata)
        val selected=opt(data,"sourcePage")?:error("Deferred original has no publisher page")
        require(safe(selected)&&samePublisher(source.url,selected)){"Deferred original lost its exact publisher source"}
        val permitted=opt(data,"memberKey")!=null||member.sha256!=null&&member.bytes!=null||
            opt(data,"version")!=null&&opt(data,"resourceIdentity")!=null
        require(permitted){"Deferred original has no exact source member identity"}
        val r=recipe(source)
        val doc=page(context,source,selected,stop){observed->
            refreshedCandidate(member,selectedMembers(observed,source,r),sameContent)!=null
        }
        require(AdaptiveProviderUrl.sameSelection(selected,doc.location())){"Deferred original publisher selection changed"}
        val match=refreshedCandidate(member,selectedMembers(doc,source,r),sameContent)
            ?:throw IOException("Selected original has changed or its exact member is unavailable")
        require(AdaptiveProviderUrl.sameSelection(selected,match.sourcePage)){"Refreshed media came from another publisher selection"}
        val sha=GalleryV11RangePolicy.digest(member.sha256)
        val exact=sha!=null&&member.bytes?.let{it>0&&it==match.bytes}==true&&GalleryV11RangePolicy.digest(match.sha)==sha
        return SelectedLocator(match.locator,exact)
    }
    private fun currentLocator(context:Context,source:Source,member:Member,stop:()->Boolean):SelectedLocator=
        if(JSONObject(member.metadata).optBoolean("refreshLocator"))refreshedLocator(context,source,member,stop,false)else SelectedLocator(member.url)
    private fun hashPrefix(file:File,length:Long,stop:()->Boolean):MessageDigest{
        require(length>=0&&file.length()>=length)
        val sha=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use{input->
            val buffer=ByteArray(256*1024);var remaining=length
            while(remaining>0){
                active(stop)
                val n=input.read(buffer,0,minOf(remaining,buffer.size.toLong()).toInt())
                require(n>0){"Original prefix changed during verification"}
                remaining-=n;sha.update(buffer,0,n)
            }
        }
        return sha
    }
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun hash(file:File,stop:()->Boolean)=hex(hashPrefix(file,file.length(),stop).digest())
    private fun checkpointHash(sha:MessageDigest):String?=runCatching{hex((sha.clone() as MessageDigest).digest())}.getOrNull()
    private fun writeReceipt(file:File,row:JSONObject){
        val atomic=android.util.AtomicFile(file);val out=atomic.startWrite()
        try{out.write(row.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}
        catch(e:Throwable){atomic.failWrite(out);throw e}
    }
    private fun readReceipt(file:File):JSONObject?=runCatching{JSONObject(android.util.AtomicFile(file).readFully().toString(Charsets.UTF_8))}.getOrNull()
    private fun atomically(from:File,to:File){
        require(from.parentFile==to.parentFile&&from.isFile&&!to.exists())
        if(!from.renameTo(to))throw IOException("Completed original could not enter private staging")
    }

    private fun verifyPayload(file:File,media:MediaRef?,format:String,stop:()->Boolean,archivePassword:String?=null){
        active(stop)
        require(file.isFile&&file.length()>0)
        if(format in subtitleTypes){
            val timing=Regex("""\d{2}:\d{2}:\d{2}[,.]\d{3}\s+-->\s+\d{2}:\d{2}:\d{2}[,.]\d{3}|\d{2}:\d{2}\.\d{3}\s+-->\s+\d{2}:\d{2}\.\d{3}""")
            var header=false;var timestamps=false;var first=true
            file.inputStream().bufferedReader(Charsets.UTF_8).useLines{lines->lines.forEach{line->
                active(stop)
                require(!line.contains('\u0000')&&!line.trimStart().startsWith("<html",true))
                if(first){header=if(format=="text/vtt")line.trimStart('\uFEFF').startsWith("WEBVTT") else line.trim().toIntOrNull()!=null;first=false}
                if(timing.containsMatchIn(line))timestamps=true
            }}
            require(header&&timestamps){"Source has no recognizable subtitle timeline"}
        }else if(media!=null){
            if(media.kind!=MediaKind.ARCHIVE||!NexusDownloadV11ArchiveTransport.validateEncryptedZipTransport(file,archivePassword,stop))
                AdaptiveProviderTransport.verifyFile(file,media)
        }
        else verifyVideo(file,null)
        active(stop)
    }
    private fun verifyVideo(file:File,expectedSeconds:Double?){
        val reader=android.media.MediaMetadataRetriever()
        try{
            file.inputStream().use{reader.setDataSource(it.fd)}
            val duration=reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0
            val width=reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?:0
            require(duration>0&&width>0){"Complete video stream is not independently playable"}
            if(expectedSeconds!=null)require(kotlin.math.abs(duration/1000.0-expectedSeconds)<=2.0){"Saved stream duration differs from complete source playlist"}
        }finally{reader.release()}
    }

    override fun retrieve(context:Context,source:Source,work:Work,member:Member,destination:File,stop:()->Boolean):File{
        active(stop)
        require(member.id in work.members.map(Member::id)&&destination.canonicalFile==destination.absoluteFile&&destination.parentFile?.isDirectory==true)
        if(SiteSession.explicitlyDisconnected(context,source.url))throw IOException("Website session has been disconnected")
        fun verifyPrimaryDuration(file:File){
            val witness=JSONObject(work.metadata).optJSONObject("verifiedPrimaryDurationPending")?:return
            if(witness.optString("member")!=member.id)return
            require(witness.optString("schema")=="nexus.video-primary-extent/1"&&member.mime.startsWith("video/"))
            val reader=android.media.MediaMetadataRetriever()
            try{
                file.inputStream().use{reader.setDataSource(it.fd)}
                val duration=reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0L
                require(NexusVideoEditionPolicy.durationMatches(witness.getDouble("durationSeconds"),duration)){
                    "Retrieved primary video does not span the publisher-declared work duration"}
            }finally{reader.release()}
        }
        val allowRetiredOriginal=retiredSelection(context,source,work,member)
        if(member.method=="browser-blob"){
            val details=JSONObject(member.metadata)
            val spec=details.optJSONObject("explicitBrowserBlob")?.let(NexusDownloadV11BrowserBlob::from)
                ?:throw IOException("Selected explicit browser attachment has no stable source proof")
            require(work.members.singleOrNull{it.id==member.id}==member&&spec.page==member.url&&spec.page==opt(details,"sourcePage")&&
                spec.key==opt(details,"memberKey")&&spec.mime==member.mime&&spec.bytes==member.bytes&&spec.sha==member.sha256&&
                AdaptiveProviderUrl.samePublisher(source.url,spec.page)){"Explicit browser attachment identity changed"}
            if(com.azrael.pixivdumpsync.ProviderRetirement.isRetired(spec.page)||com.azrael.pixivdumpsync.ProviderRetirement.isRetired(source.url))
                require(allowRetiredOriginal(spec.page)){"Historical website entry is not an authorized registered or explicitly selected source"}
            return NexusDownloadV11BrowserBlob.read(context,source.url,spec,destination,stop){file->
                when{
                    member.mime=="text/plain"->NexusDownloadV11WrittenText.verify(file,stop)
                    member.mime in NexusDownloadV11WrittenProse.mimes->{
                        require(work.module=="Books"&&JSONObject(work.metadata).optString("bookFormat")=="written"&&NexusDownloadV11WrittenProse.matches(member.name,member.mime))
                        NexusDownloadV11WrittenProse.verify(file,member.mime,stop)
                    }
                    else->{
                        val media=MediaRef(SourceId.ADAPTIVE,member.id,work.id,details.optInt("index"),spec.page,spec.page,spec.page,
                            member.mime,kind(member.mime),expectedOriginalBytes=spec.bytes)
                        verifyPayload(file,media,member.mime,stop)
                        verifyPrimaryDuration(file)
                    }
                }
            }
        }
        val details=JSONObject(member.metadata)
        val publisherReferer=opt(details,"referer")?:opt(JSONObject(work.metadata),"workUrl")?:source.url
        require(safe(publisherReferer)&&AdaptiveProviderUrl.sameProvider(source.url,publisherReferer))
        val part=File(destination.parentFile,destination.name+".download.part")
        val journal=File(destination.parentFile,destination.name+".download.pin")
        val receivedJournal=File(destination.parentFile,destination.name+".received")
        val verified=File(destination.parentFile,destination.name+".verified")
        require(listOf(part,journal,receivedJournal,verified).all{it.canonicalFile==it.absoluteFile})
        // A selected original with exact publisher SHA and extent can
        // recover a complete already received private file without a
        // renewed remote token. A transient member is eligible only when
        // its retained URL is the exact current publisher selection page;
        // manifest/share/dependency/browser paths retain their own authority.
        val declaredSha=GalleryV11RangePolicy.digest(member.sha256)
        val declaredBytes=member.bytes?.takeIf{it>0}
        val retainedTransient=member.method=="web-refresh"&&details.optBoolean("refreshLocator")&&
            opt(details,"sourcePage")==member.url&&AdaptiveProviderUrl.samePublisher(source.url,member.url)
        if((member.method=="direct"||retainedTransient)&&declaredSha!=null&&declaredBytes!=null&&safe(member.url)&&
            (!com.azrael.pixivdumpsync.ProviderRetirement.isRetired(member.url)||allowRetiredOriginal(member.url))){
            val complete=if(destination.isFile)destination else part.takeIf{it.isFile}
            if(complete!=null&&complete.length()==declaredBytes&&hash(complete,stop)==declaredSha){
                val selectedKind=kind(member.mime)
                if(member.mime=="text/plain")NexusDownloadV11WrittenText.verify(complete,stop)
                else if(member.mime in NexusDownloadV11WrittenProse.mimes){
                    require(work.module=="Books"&&JSONObject(work.metadata).optString("bookFormat")=="written"&&
                        NexusDownloadV11WrittenProse.matches(member.name,member.mime))
                    NexusDownloadV11WrittenProse.verify(complete,member.mime,stop)
                }else{
                    // Read actual format evidence from the existing complete
                    // bytes, rather than manufacturing a network probe receipt.
                    val prefix=ByteArray(minOf(declaredBytes,AdaptiveProviderTransport.PROBE_BYTES.toLong()).toInt())
                    complete.inputStream().use{input->
                        var offset=0
                        while(offset<prefix.size){
                            active(stop);val n=input.read(prefix,offset,prefix.size-offset)
                            if(n<=0)throw IOException("Completed private original changed during format verification")
                            offset+=n
                        }
                    }
                    var width:Int?=null;var height:Int?=null
                    if(selectedKind!=MediaKind.FILE){
                        OriginalPayloadVerifier.verify(selectedKind,declaredBytes,prefix,prefix.size)
                        val detected=OriginalPayloadVerifier.detectedMime(prefix,declaredBytes)
                        if(selectedKind==MediaKind.IMAGE){
                            val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                            android.graphics.BitmapFactory.decodeFile(complete.path,bounds)
                            require(bounds.outWidth>0&&bounds.outHeight>0&&
                                (bounds.outMimeType?:detected)==member.mime)
                            width=bounds.outWidth;height=bounds.outHeight
                            details.optInt("width",0).takeIf{it>0}?.let{require(width==it)}
                            details.optInt("height",0).takeIf{it>0}?.let{require(height==it)}
                        }else require(detected==member.mime||member.mime=="application/x-archive"&&selectedKind==MediaKind.ARCHIVE&&
                            detected!=null&&kind(detected)==MediaKind.ARCHIVE)
                    }
                    val exactMedia=MediaRef(SourceId.ADAPTIVE,member.id,work.id,details.optInt("index"),member.url,member.url,publisherReferer,
                        member.mime,selectedKind,expectedOriginalWidth=width,expectedOriginalHeight=height,expectedOriginalBytes=declaredBytes)
                    val password=if(work.module=="Cosplays"&&selectedKind==MediaKind.ARCHIVE)
                        opt(details,"publisherArchivePassword")?:opt(meta(source),"archivePassword") else null
                    verifyPayload(complete,if(member.mime in subtitleTypes)null else exactMedia,member.mime,stop,password)
                }
                verifyPrimaryDuration(complete)
                active(stop)
                if(complete==part){
                    require(!destination.exists())
                    writeReceipt(verified,JSONObject().put("member",member.id).put("bytes",declaredBytes)
                        .put("sha256",declaredSha).put("publisherShaVerified",true))
                    atomically(part,destination)
                }
                android.util.AtomicFile(journal).delete();android.util.AtomicFile(receivedJournal).delete()
                return destination
            }
        }
        val selectedLocator=currentLocator(context,source,member,stop)
        val landing=selectedLocator.address
        var locatorExact=selectedLocator.exactBytes
        val dependency=member.method=="exact-package-dependency"
        if(dependency)require(NexusDownloadV11Specialist.exactDependency(source,work,member)){"Unbound package dependency declaration"}
        val mediaType=member.mime
        val mediaKind=kind(mediaType)
        val archivePassword=if(work.module=="Cosplays"&&mediaKind==MediaKind.ARCHIVE)
            opt(details,"publisherArchivePassword")?:opt(meta(source),"archivePassword") else null
        val resolution=if(member.method=="publisher-archive"){
            require(mediaKind==MediaKind.ARCHIVE)
            val provider=opt(details,"publisherArchiveProvider")?:throw IOException("Selected archive bridge lost its publisher identity")
            // Reuse the existing selected-link resolver directly. This
            // operation only resolves a file the publisher already links;
            // it does not start gallery synchronization or publication.
            active(stop)
            NexusDownloadSelectedArchive(context,publisherReferer,landing,stop).resolveOriginalTarget(landing,publisherReferer,provider).also{
                active(stop)
                require(AdaptiveProviderUrl.parse(it.url)!=null){"Archive publisher did not expose a public HTTPS original"}
            }
        }else null
        var locator=resolution?.url?:landing
        val referer=resolution?.publisherReferer?.takeIf{AdaptiveProviderUrl.parse(it)!=null}?:publisherReferer
        if(member.method=="hls-finite")return finiteStream(context,source,locator,referer,destination,stop,allowRetiredOriginal).also(::verifyPrimaryDuration)
        if(member.method=="segment-video")return NexusDownloadV11Segmented.retrieve(context,source.url,locator,referer,
            opt(JSONObject(work.metadata),"originalAudioLanguage")?:opt(meta(source),"originalAudioLanguage"),destination,stop,
            allowRetiredOriginal=allowRetiredOriginal).also(::verifyPrimaryDuration)
        val worker=if(resolution!=null)AdaptiveProviderTransport(context,referer,{!stop()&&!Thread.currentThread().isInterrupted},
            allowRetiredOriginal=allowRetiredOriginal)
            else transport(context,source,stop,allowRetiredOriginal)
        val subtitle=mediaType in subtitleTypes
        val textPayload=mediaType=="text/plain"
        val standalonePayload=mediaType in NexusDownloadV11WrittenProse.mimes
        if(standalonePayload)require(work.module=="Books"&&JSONObject(work.metadata).optString("bookFormat")=="written"&&
            NexusDownloadV11WrittenProse.matches(member.name,mediaType)){"Standalone prose requires an explicitly classified written edition"}
        // Plain text has no reliable magic beyond its encoding. The exact
        // typed member, actual response type/extent and strict streaming
        // Unicode verification below are its transport authority. No
        // duplicate prefix-only network request is necessary.
        val refreshableDirect=member.method in setOf("direct","web-refresh")&&resolution==null&&opt(details,"sourcePage")!=null&&
            (declaredSha!=null&&declaredBytes!=null||opt(details,"resourceIdentity")!=null&&opt(details,"version")!=null)
        var locatorRefreshed=false
        fun renewLocator():Boolean{
            if(!refreshableDirect||locatorRefreshed)return false
            locatorRefreshed=true;active(stop)
            val fresh=refreshedLocator(context,source,member,stop,true)
            if(fresh.address==locator)return false
            locator=fresh.address;locatorExact=fresh.exactBytes
            return true
        }
        fun inspectOriginal()=worker.verifyV11(AdaptiveCandidate(locator,referer,mediaKind,fileFormat=AdaptiveFileFormat.fromMime(mediaType)))
        var probed=if(subtitle||dependency||textPayload||standalonePayload)null else{
            val firstProbe=try{inspectOriginal()}catch(e:HttpStatusException){
                // Do not convert account denial, challenge or rate limit into
                // a different retrieval path. A positively disappeared file
                // may be replaced only by actual independently bound evidence.
                if(e.code !in setOf(404,410)||!renewLocator())throw e
                inspectOriginal()
            }
            firstProbe?:if(renewLocator())inspectOriginal()
                ?:throw IOException("Publisher does not expose a verified original of the selected type")
            else throw IOException("Publisher does not expose a verified original of the selected type")
        }
        fun validateProbe(observed:AdaptiveOriginal){
            require(observed.mime==mediaType||(resolution!=null||mediaType=="application/x-archive")&&mediaKind==MediaKind.ARCHIVE&&kind(observed.mime)==MediaKind.ARCHIVE){
                "Publisher original format differs from the selected member"
            }
            if(member.bytes!=null&&observed.expectedBytes!=null)require(member.bytes==observed.expectedBytes){"Original extent differs from recorded membership"}
            details.optInt("width",0).takeIf{it>0}?.let{require(observed.width==it){"Original width differs from recorded publisher evidence"}}
            details.optInt("height",0).takeIf{it>0}?.let{require(observed.height==it){"Original height differs from recorded publisher evidence"}}
            opt(details,"observedTag")?.takeIf{GalleryRangePolicy.strong(it)&&
                !((locatorRefreshed||locatorExact)&&declaredSha!=null&&declaredBytes!=null)}?.let{
                require(observed.observedTag==it){"Selected original revision differs from recorded publisher evidence"}
            }
        }
        probed?.let(::validateProbe)
        resolution?.expectedBytes?.let{size->
            require((member.bytes==null||member.bytes==size)&&(probed?.expectedBytes==null||probed?.expectedBytes==size)){"Archive share extent changed after selection"}
        }
        val expected=resolution?.expectedBytes?:member.bytes?:probed?.expectedBytes
        fun selectedMedia()=MediaRef(SourceId.ADAPTIVE,member.id,work.id,details.optInt("index"),locator,locator,referer,
            probed?.mime?:mediaType,mediaKind,expectedOriginalWidth=probed?.width,expectedOriginalHeight=probed?.height,
            expectedOriginalBytes=expected,observedTag=probed?.observedTag?:if(textPayload||standalonePayload)
                opt(details,"observedTag")?.takeIf{GalleryRangePolicy.strong(it)&&!((locatorRefreshed||locatorExact)&&declaredSha!=null&&declaredBytes!=null)}else null)
        var media=selectedMedia()
        fun verifySelected(file:File){
            if(textPayload)NexusDownloadV11WrittenText.verify(file,stop)
            else if(standalonePayload)NexusDownloadV11WrittenProse.verify(file,mediaType,stop)
            else if(!dependency)verifyPayload(file,if(subtitle)null else media,mediaType,stop,archivePassword)
            else{
                // Exact publisher SHA, final length and transport pin are
                // mandatory below. Opaque binaries are valid package members;
                // do not impose an unrelated standalone-format requirement.
                // Multi-file geometry is validated against the whole package.
                require(file.isFile&&file.length()>0)
                val format=AdaptiveFileFormat.fromName(member.relativePath)
                if(format!=null&&format !in setOf(AdaptiveFileFormat.GLTF,AdaptiveFileFormat.GLB))format.verifyFile(file)
            }
            verifyPrimaryDuration(file)
        }
        if(destination.isFile){
            // A prior replacement's local sidecar never grants ownership.
            // Reverify complete bytes against the exact selected member.
            val seal=File(destination.parentFile,destination.name+".verified")
            val known=readReceipt(seal)
            if(known!=null&&known.optString("member")==member.id&&known.optLong("bytes")==destination.length()&&
                known.optString("sha256")==hash(destination,stop)&&
                (resolution?.expectedMd5==null||known.optString("publisherMd5").equals(resolution.expectedMd5,true))&&
                (media.observedTag==null||known.optString("observedTag")==media.observedTag)&&
                (member.sha256==null||known.optString("sha256").equals(member.sha256,true))&&
                (expected==null||expected==destination.length())){
                verifySelected(destination);return destination
            }
            throw IOException("Existing unverified destination requires separate staging recovery")
        }
        val ready=readReceipt(verified)
        if(part.isFile&&ready!=null&&ready.optString("member")==member.id&&ready.optLong("bytes")==part.length()&&
            ready.optString("sha256")==hash(part,stop)&&(expected==null||expected==part.length())&&
            (resolution?.expectedMd5==null||ready.optString("publisherMd5").equals(resolution.expectedMd5,true))&&
            (media.observedTag==null||ready.optString("observedTag")==media.observedTag)&&
            (member.sha256==null||ready.optString("sha256").equals(member.sha256,true))){
            verifySelected(part);atomically(part,destination);journal.delete();return destination
        }
        // A successful HTTP EOF/extent is a distinct durable custody
        // checkpoint, not a finished or published original. Retain it before
        // asset/archive verification so an interruption there never repeats
        // a complete non-range transfer. Bind the exact catalogue revision.
        val binding=digest(JSONObject().put("source",source.id).put("work",work.id)
            .put("edition",work.edition).put("member",member.id).put("url",member.url)
            .put("metadata",member.metadata).put("method",member.method).put("mime",member.mime)
            .put("relativePath",member.relativePath).put("bytes",member.bytes?:JSONObject.NULL)
            .put("sha256",member.sha256?:JSONObject.NULL).toString())
        fun finishReceived(sha:String):File{
            if(member.sha256!=null&&!member.sha256.equals(sha,true)){
                android.util.AtomicFile(receivedJournal).delete();journal.delete();part.delete();throw IOException("Publisher source digest mismatch")
            }
            verifySelected(part)
            val publisherMd5=resolution?.expectedMd5?.let{expectedMd5->
                val observed=MessageDigest.getInstance("MD5")
                part.inputStream().buffered().use{input->
                    val buffer=ByteArray(256*1024)
                    while(true){active(stop);val n=input.read(buffer);if(n<0)break;if(n>0)observed.update(buffer,0,n)}
                }
                hex(observed.digest()).also{
                    if(!it.equals(expectedMd5,true)){
                        android.util.AtomicFile(receivedJournal).delete();journal.delete();part.delete()
                        throw IOException("Selected share original digest mismatch")
                    }
                }
            }
            writeReceipt(File(destination.parentFile,destination.name+".verified"),JSONObject().put("member",member.id)
                .put("bytes",part.length()).put("sha256",sha).put("observedTag",media.observedTag).put("publisherMd5",publisherMd5))
            atomically(part,destination)
            journal.delete();android.util.AtomicFile(receivedJournal).delete()
            return destination
        }
        val completed=readReceipt(receivedJournal)
        if(part.isFile&&completed!=null&&completed.optString("binding")==binding&&
            completed.optLong("bytes")==part.length()&&part.length()>0&&
            completed.optString("sha256").matches(extentPattern)&&
            (expected==null||expected==part.length())&&
            (media.observedTag==null||completed.optString("observedTag")==media.observedTag)&&
            completed.optString("publisherMd5")==resolution?.expectedMd5.orEmpty()){
            val sha=hash(part,stop)
            if(sha==completed.optString("sha256"))return finishReceived(sha)
        }
        // Never allow an older completed-body receipt to describe bytes from
        // a new attempt, including a newly resumed valid prefix.
        android.util.AtomicFile(receivedJournal).delete()
        val retained=readReceipt(journal)
        // A digest-only resume may use only the independently declared
        // complete member extent, never the size inferred by a probe.
        val exactWholeSha=declaredSha?.takeIf{declaredBytes!=null&&declaredBytes==expected}
        // A protected, positively verified probe binds the actual effective
        // response address. A selected refresh may also carry the complete
        // publisher digest and extent, even for text without a prefix probe.
        // Do not infer identity merely from a fresh URL or matching ETag.
        fun rebindExact(p:GalleryV11RangePin):GalleryV11RangePin?{
            val observed=probed
            if(!locatorExact&&(observed==null||observed.expectedBytes!=expected))return null
            val address=observed?.effectiveAddress?:locator.takeIf{locatorExact}?:return null
            return GalleryV11RangePolicy.rebindVerifiedExact(p,address,exactWholeSha,expected,media.observedTag)
        }
        var prefixDigest:MessageDigest?=null
        var prefixSeal:String?=null
        fun writePin(pin:GalleryV11RangePin,sha:String){
            writeReceipt(journal,JSONObject().put("schema","nexus-v11-range/2").put("binding",binding)
                .put("member",member.id).put("offset",pin.offset).put("total",pin.total)
                .put("etag",pin.etag?:JSONObject.NULL).put("urlHash",pin.urlHash)
                .put("wholeSha256",pin.wholeSha256?:JSONObject.NULL).put("sha256",sha))
        }
        val retainedPin=retained?.takeIf{part.isFile&&it.optString("member")==member.id&&it.optLong("offset") in 1L..part.length()}
            ?.let{row->
                val legacy=row.optString("schema").isEmpty()
                val bound=row.optString("schema")=="nexus-v11-range/2"&&row.optString("binding")==binding
                // Old receipts do not bind the exact catalogue revision.
                // They are usable only when the currently declared digest
                // or current strong tag independently confirms that revision.
                val tag=opt(row,"etag")?.takeIf(GalleryRangePolicy::strong)
                val oldIdentity=legacy&&((exactWholeSha!=null&&declaredBytes==row.optLong("total"))||
                    (tag!=null&&tag==media.observedTag&&expected==row.optLong("total")))
                val recordedDigest=GalleryV11RangePolicy.digest(opt(row,"wholeSha256"))
                val sameWhole=row.optString("schema")=="nexus-v11-range/2"&&exactWholeSha!=null&&recordedDigest==exactWholeSha&&row.optLong("total")==expected
                if(!bound&&!oldIdentity&&!sameWhole)return@let null
                if(!legacy&&recordedDigest!=null&&recordedDigest!=exactWholeSha)return@let null
                val originalPin=GalleryV11RangePin(row.optLong("offset"),row.optLong("total"),tag,row.optString("urlHash"),
                    if(legacy)exactWholeSha else recordedDigest)
                val pinned=rebindExact(originalPin)?:originalPin
                if(!GalleryV11RangePolicy.valid(pinned)||pinned.offset !in 1L until pinned.total||
                    (expected!=null&&pinned.total!=expected)||(media.observedTag!=null&&media.observedTag!=pinned.etag))null
                else{
                    val state=hashPrefix(part,pinned.offset,stop)
                    val check=checkpointHash(state)
                    if((check?:hex(state.digest()))!=row.optString("sha256"))null
                    else{
                        prefixDigest=if(check!=null)state else hashPrefix(part,pinned.offset,stop)
                        prefixSeal=row.getString("sha256")
                        // Crash recovery discards only the unsealed suffix.
                        RandomAccessFile(part,"rw").use{it.setLength(pinned.offset);it.fd.sync()}
                        if(pinned!=originalPin||!bound)writePin(pinned,row.getString("sha256"))
                        pinned
                    }
                }
            }
        var pin=retainedPin
        var receivedSha:String?=null
        // Each positively advancing bounded 206 consumes its actual byte
        // interval. A transport inspection/work window can stop the loop,
        // but the last sealed offset remains durable for a later agent wake.
        // A genuinely non-ranging 200 replacement always starts at zero.
        var restarted=false
        while(receivedSha==null){
            active(stop)
            val requestedPin=pin
            val response=try{worker.openV11(media,requestedPin)}catch(e:HttpStatusException){
                // A selected original can disappear after several valid
                // bounded responses, not just during its first probe. Renew
                // only the same publisher selection. If and only if complete
                // digest/extent authority survives, keep the already rehashed
                // private prefix and bind the actual new effective address.
                if(e.code in setOf(404,410)&&renewLocator()){
                    if(probed!=null){
                        val next=inspectOriginal()?:throw IOException("Refreshed original format unavailable")
                        validateProbe(next)
                        require(expected==null||next.expectedBytes==null||next.expectedBytes==expected){"Refreshed original extent changed"}
                        probed=next
                    }
                    media=selectedMedia()
                    val renewed=requestedPin?.let(::rebindExact)
                    if(renewed!=null){
                        pin=renewed;writePin(renewed,checkNotNull(prefixSeal))
                    }else{
                        pin=null;prefixDigest=null;prefixSeal=null
                        android.util.AtomicFile(journal).delete()
                    }
                    continue
                }
                if(requestedPin!=null&&!restarted&&e.code==416){
                    restarted=true;pin=null;prefixDigest=null;prefixSeal=null
                    // Keep the old private bytes until a replacement passes
                    // format/extent checks; do not send the refused range again.
                    android.util.AtomicFile(journal).delete()
                    continue
                }
                throw e
            }
            val window=requestedPin?.let{GalleryV11RangePolicy.window(it,response)}
            if(response.statusCode!=200&&window==null){
                response.close()
                if(requestedPin!=null&&!restarted){
                    restarted=true;pin=null;prefixDigest=null;prefixSeal=null
                    android.util.AtomicFile(journal).delete()
                    continue
                }
                throw IOException("Original returned an unverified partial response")
            }
            response.use{
                active(stop)
                if(textPayload)require(response.contentType.orEmpty().lowercase(Locale.ROOT) in setOf("text/plain","application/octet-stream","")){
                    "Selected written original returned another content type"
                }
                if(standalonePayload)require(NexusDownloadV11WrittenProse.acceptsResponse(mediaType,response.contentType)){
                    "Selected standalone document returned another content type"
                }
                if(dependency)require(!response.contentType.orEmpty().startsWith("text/html",true)){"Dependency provider returned a page rather than an original"}
                val append=window!=null
                val total=if(append)checkNotNull(requestedPin).total else expected?:response.contentLength.takeIf{it>0}
                if(total!=null&&response.statusCode==200&&response.contentLength>=0)require(response.contentLength==total)
                val begin=window?.begin?:0L
                val end=window?.endExclusive?:total
                val effectiveTotal=total?:-1L
                if(total!=null)GalleryRangePolicy.requireSpace(destination.parentFile!!.usableSpace,total-begin,if(append)0 else part.length())
                val validator=if(append)requestedPin else total?.let{GalleryV11RangePolicy.newPin(response,it,exactWholeSha)}
                if(!append&&textPayload)NexusDownloadV11WrittenText.replacement(response.input,effectiveTotal,stop)
                else if(!append&&!subtitle&&!dependency&&!standalonePayload)GalleryRangePolicy.replacementPrefix(response.input,effectiveTotal,mediaKind,
                    AdaptiveFileFormat.fromMime(media.mimeHint),{active(stop)})
                if(!append)android.util.AtomicFile(journal).delete()
                RandomAccessFile(part,"rw").use{out->
                    if(!append)out.setLength(0)
                    out.seek(begin);val buffer=ByteArray(256*1024);var bytes=begin;var sealed=begin
                    val running=if(append)checkNotNull(prefixDigest) else MessageDigest.getInstance("SHA-256")
                    val initialSeal=if(append)checkNotNull(prefixSeal)else null
                    var checkpointedSha=initialSeal
                    var invalidInterval=false
                    fun rejectInterval(message:String):Nothing{
                        // Explicitly malformed transport intervals cannot
                        // replace the previous complete range boundary. An
                        // interruption is different: its proven prefix may
                        // retain periodic resume checkpoints.
                        invalidInterval=true
                        if(append){
                            out.setLength(begin);out.fd.sync()
                            writePin(checkNotNull(requestedPin),checkNotNull(initialSeal))
                        }else android.util.AtomicFile(journal).delete()
                        throw IOException(message)
                    }
                    fun checkpoint(recompute:Boolean=false){
                        val receiptPin=validator?:return
                        if(bytes<=sealed||bytes>=receiptPin.total)return
                        val digest=checkpointHash(running)?:if(recompute){
                            // The ordinary SHA provider normally supports a
                            // clone. A complete bounded window must still be
                            // resumable on a provider without that capability.
                            out.fd.sync();hex(hashPrefix(part,bytes,stop).digest())
                        }else return
                        out.fd.sync()
                        writePin(receiptPin.copy(offset=bytes),digest)
                        sealed=bytes;checkpointedSha=digest
                    }
                    try{
                        while(true){
                            active(stop)
                            val n=response.input.read(buffer);if(n<0)break;if(n==0)continue
                            if(total==null)GalleryRangePolicy.requireSpace(destination.parentFile!!.usableSpace,n.toLong())
                            val next=Math.addExact(bytes,n.toLong())
                            if(end!=null&&next>end)rejectInterval("Original response exceeds its proven byte interval")
                            out.write(buffer,0,n);running.update(buffer,0,n);bytes=next
                            if(bytes-sealed>=8L*1024*1024)checkpoint()
                        }
                        out.fd.sync()
                        if(bytes<=begin||end!=null&&bytes!=end)
                            rejectInterval("Original response ended before its proven byte interval")
                        if(total!=null&&bytes<total){
                            // Exact bounded EOF, not whole original EOF.
                            require(append&&validator!=null)
                            checkpoint(recompute=true)
                            require(sealed==bytes){"Bounded original range could not be sealed"}
                            pin=checkNotNull(validator).copy(offset=bytes)
                            prefixDigest=running;prefixSeal=checkNotNull(checkpointedSha)
                        }else{
                            val sha=hex(running.digest())
                            writeReceipt(receivedJournal,JSONObject().put("binding",binding).put("bytes",bytes)
                                .put("sha256",sha).put("observedTag",media.observedTag).put("publisherMd5",resolution?.expectedMd5.orEmpty()))
                            receivedSha=sha
                            // No need to seal a prefix after complete EOF.
                            sealed=bytes
                        }
                    }catch(e:java.net.ProtocolException){
                        if(!stop()&&!Thread.currentThread().isInterrupted)
                            rejectInterval("Original response violated its proven HTTP interval")
                        throw e
                    }finally{if(!invalidInterval)checkpoint()}
                }
            }
        }
        // The complete streamed SHA covers every original byte, including
        // the independently rehashed durable prefix. No bounded range was
        // presented as an original. Ordinary format, full member digest and
        // custody verification still run before the caller may publish.
        return finishReceived(checkNotNull(receivedSha))
    }

    internal data class Segment(val url:String,val seconds:Double)
    private fun readManifest(context:Context,source:Source,url:String,referer:String,stop:()->Boolean,
                             allowRetiredOriginal:(String)->Boolean):Pair<String,String>{
        val request=MediaRef(SourceId.ADAPTIVE,digest(url),"playlist",0,url,url,referer,manifestMime,MediaKind.FILE)
        return transport(context,source,stop,allowRetiredOriginal).open(request).use{response->
            require(response.statusCode==200&&response.contentRange==null){"Partial stream playlist"}
            val max=(Runtime.getRuntime().maxMemory()/32).coerceAtLeast(64*1024L)
            val output=java.io.ByteArrayOutputStream()
            val buffer=ByteArray(32*1024);var bytes=0L
            while(true){active(stop);val n=response.input.read(buffer);if(n<0)break;if(n==0)continue
                bytes+=n;require(bytes<=max){"Stream playlist exceeds actual available inspection memory"};output.write(buffer,0,n)}
            require(response.contentLength<0||bytes==response.contentLength){"Incomplete stream playlist"}
            val raw=output.toString("UTF-8")
            require(raw.trimStart('\uFEFF').startsWith("#EXTM3U")){"Publisher returned no HLS playlist"}
            raw to response.finalUrl
        }
    }
    internal fun finiteSegments(raw:String,address:String):List<Segment>{
        val lines=raw.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
        require(lines.any{it=="#EXT-X-ENDLIST"}&&lines.none{line->
            line.startsWith("#EXT-X-STREAM-INF")||line.startsWith("#EXT-X-BYTERANGE")||
                line.startsWith("#EXT-X-MAP")||line.startsWith("#EXT-X-DISCONTINUITY")||
                line.startsWith("#EXT-X-KEY:")&&!line.substringAfter(':').startsWith("METHOD=NONE")
        }){"Only a complete, unencrypted, independently playable finite transport-stream rendition is supported by this method"}
        var duration:Double?=null
        val segments=ArrayList<Segment>()
        for(line in lines){
            if(line.startsWith("#EXTINF:")){
                require(duration==null)
                duration=line.substringAfter(':').substringBefore(',').toDoubleOrNull()?.takeIf{it>0&&it.isFinite()}
                    ?:throw IOException("Invalid HLS fragment duration")
            }else if(!line.startsWith('#')){
                val seconds=duration?:throw IOException("Stream member lacks exact duration")
                val url=AdaptiveProviderUrl.resolve(address,line)?:throw IOException("Invalid HLS fragment locator")
                require(AdaptiveProviderUrl.parse(url)?.host==AdaptiveProviderUrl.parse(address)?.host){"Fragment redirects outside the selected stream origin"}
                segments+=Segment(url,seconds);duration=null
            }
        }
        require(duration==null&&segments.isNotEmpty())
        return segments
    }
    /** A master inventory represents editions of the same publisher
     * stream, unlike unrelated same-title uploads. Select the highest
     * advertised self-contained rendition whose actual finite media law
     * verifies. Never discard an independent audio/subtitle group. */
    private fun selectedPlaylist(context:Context,source:Source,locator:String,referer:String,stop:()->Boolean,
                                 allowRetiredOriginal:(String)->Boolean):Triple<String,String,List<Segment>>{
        val (master,address)=readManifest(context,source,locator,referer,stop,allowRetiredOriginal)
        if(!master.contains("#EXT-X-STREAM-INF:"))return Triple(master,address,finiteSegments(master,address))
        val lines=master.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
        val attr=Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]+)""")
        fun attributes(line:String)=attr.findAll(line.substringAfter(':')).associate{it.groupValues[1] to it.groupValues[2].trim('"')}
        val separateAudio=lines.filter{it.startsWith("#EXT-X-MEDIA:")}.map(::attributes)
            .filter{it["TYPE"]=="AUDIO"&&!it["URI"].isNullOrBlank()}.mapNotNull{it["GROUP-ID"]}.toSet()
        val separateSubtitles=lines.filter{it.startsWith("#EXT-X-MEDIA:")}.map(::attributes)
            .filter{it["TYPE"]=="SUBTITLES"&&!it["URI"].isNullOrBlank()}.mapNotNull{it["GROUP-ID"]}.toSet()
        data class Variant(val address:String,val area:Long,val bitrate:Long)
        val variants=ArrayList<Variant>()
        for(i in lines.indices){
            val line=lines[i];if(!line.startsWith("#EXT-X-STREAM-INF:"))continue
            val data=attributes(line)
            if(data["AUDIO"]?.let{it in separateAudio}==true||data["SUBTITLES"]?.let{it in separateSubtitles}==true)continue
            val next=lines.getOrNull(i+1)?.takeUnless{it.startsWith('#')}?:continue
            val url=AdaptiveProviderUrl.resolve(address,next)?:continue
            if(AdaptiveProviderUrl.parse(url)?.host!=AdaptiveProviderUrl.parse(address)?.host)continue
            val dimensions=data["RESOLUTION"]?.split('x')
            val area=dimensions?.takeIf{it.size==2}?.let{values->
                val w=values[0].toLongOrNull()?.takeIf{it in 1L..Int.MAX_VALUE.toLong()}
                val h=values[1].toLongOrNull()?.takeIf{it in 1L..Int.MAX_VALUE.toLong()}
                if(w!=null&&h!=null)w*h else 0L
            }?:0L
            val bitrate=(data["AVERAGE-BANDWIDTH"]?:data["BANDWIDTH"])?.toLongOrNull()?.takeIf{it>0}?:continue
            variants+=Variant(url,area,bitrate)
        }
        for(variant in variants.distinctBy{it.address}.sortedWith(compareByDescending<Variant>{it.area}.thenByDescending{it.bitrate})){
            active(stop)
            val (media,url)=readManifest(context,source,variant.address,referer,stop,allowRetiredOriginal)
            // Unsupported media shape is not proof of missing content; a
            // different publisher-declared self-contained rendition may be
            // supported. A genuine connection/authorization error is not
            // silently treated as a lower-quality fallback.
            val segments=try{finiteSegments(media,url)}catch(e:IllegalArgumentException){continue}
            return Triple(master+"\n"+media,url,segments)
        }
        throw IOException("The selected master has no verified complete self-contained transport-stream rendition")
    }
    private fun finiteStream(context:Context,source:Source,locator:String,referer:String,destination:File,stop:()->Boolean,
                             allowRetiredOriginal:(String)->Boolean):File{
        val route=com.asterion.videoflow.NetworkRoute.bindSystemAcquisition(context,source.url,locator)
        val (manifest,_,segments)=selectedPlaylist(context,source,locator,referer,stop,allowRetiredOriginal)
        val identity=digest(manifest)
        val dir=File(destination.parentFile,destination.name+".segments")
        require(dir.canonicalFile==dir.absoluteFile&&(dir.isDirectory||dir.mkdirs()))
        val assembled=File(destination.parentFile,destination.name+".stream.part")
        val verified=File(destination.parentFile,destination.name+".stream.verified")
        if(destination.isFile){
            val seal=runCatching{JSONObject(verified.readText())}.getOrNull()
            require(seal!=null&&seal.optString("playlist")==identity&&seal.optString("sha256")==hash(destination,stop)&&
                seal.optLong("bytes")==destination.length()){"Existing stream is not the selected complete rendition"}
            verifyVideo(destination,segments.sumOf{it.seconds});return destination
        }
        val files=segments.mapIndexed{index,segment->
            active(stop);route.checkCurrent();route.requireSameRoute(segment.url)
            val slot=digest(identity+"\n"+index+"\n"+segment.url)
            val file=File(dir,slot);val seal=File(dir,slot+".json")
            val prior=runCatching{JSONObject(seal.readText())}.getOrNull()
            if(file.isFile&&prior!=null&&prior.optLong("bytes")==file.length()&&prior.optString("sha256")==hash(file,stop))return@mapIndexed file
            val part=File(dir,slot+".part");if(part.exists())require(part.delete())
            val media=MediaRef(SourceId.ADAPTIVE,slot,"playlist",index,segment.url,segment.url,referer,"video/mp2t",MediaKind.VIDEO)
            transport(context,source,stop,allowRetiredOriginal).open(media).use{response->
                require(response.statusCode==200&&response.contentRange==null)
                if(response.contentLength>0)GalleryRangePolicy.requireSpace(dir.usableSpace,response.contentLength)
                java.io.FileOutputStream(part).use{out->
                    val packet=ByteArray(188)
                    var bytes=0L
                    while(true){
                        active(stop)
                        val first=response.input.read()
                        if(first<0)break
                        require(first==0x47){"Stream fragment was not an MPEG transport packet"}
                        packet[0]=first.toByte()
                        var offset=1
                        while(offset<packet.size){val count=response.input.read(packet,offset,packet.size-offset)
                            if(count<0)throw IOException("Incomplete HLS transport packet");if(count>0)offset+=count}
                        if(response.contentLength<=0&&bytes%(188L*1024)==0L)GalleryRangePolicy.requireSpace(dir.usableSpace,188L*1024)
                        out.write(packet);bytes+=packet.size
                    }
                    require(bytes>0&&(response.contentLength<0||bytes==response.contentLength)){"Fragment ended before its proven extent"}
                    out.fd.sync()
                }
            }
            if(file.exists())require(file.delete())
            atomically(part,file)
            seal.writeText(JSONObject().put("bytes",file.length()).put("sha256",hash(file,stop)).toString())
            file
        }
        active(stop);route.checkCurrent()
        val total=files.fold(0L){sum,f->Math.addExact(sum,f.length())}
        GalleryRangePolicy.requireSpace(destination.parentFile!!.usableSpace,total,assembled.length())
        java.io.FileOutputStream(assembled).use{out->
            val buffer=ByteArray(256*1024);var bytes=0L
            for(file in files)file.inputStream().buffered().use{input->
                while(true){active(stop);val n=input.read(buffer);if(n<0)break;if(n>0){out.write(buffer,0,n);bytes+=n}}
            }
            require(bytes==total);out.fd.sync()
        }
        verifyVideo(assembled,segments.sumOf{it.seconds})
        val sha=hash(assembled,stop)
        verified.writeText(JSONObject().put("playlist",identity).put("bytes",assembled.length()).put("sha256",sha).toString())
        atomically(assembled,destination)
        // The common agent owns the completed original from this point.
        // Remove only the local transport fragments, never the source or a
        // remote original.
        dir.deleteRecursively()
        return destination
    }

    override fun outputs(context:Context,source:Source,work:Work,files:Map<String,File>,directory:File,stop:()->Boolean):List<Output>{
        fun companionOutput(member:Member,file:File):Output?=if(member.method=="segment-video"){
            NexusDownloadV11Segmented.subtitle(file,stop)?.let{subtitle->
                val name=member.name.substringBeforeLast('.')+".en.vtt"
                Output(subtitle,name,"text/vtt",member.destinationModule?:work.module,listOf(member.id),name)
            }
        }else null
        if(work.module!="Cosplays")return super<Adapter>.outputs(context,source,work,files,directory,stop)+
            work.members.mapNotNull{member->companionOutput(member,checkNotNull(files[member.id]))}
        val result=ArrayList<Output>()
        val hashes=hashMapOf<String,Int>()
        val expected=JSONObject(work.metadata)
        var logicalPhotos=0L;var logicalVideos=0L
        for(member in work.members){
            active(stop)
            val file=checkNotNull(files[member.id])
            if(member.mime.startsWith("image/")||member.mime.startsWith("video/")){
                if(member.mime.startsWith("image/"))logicalPhotos++ else logicalVideos++
                val sha=hash(file,stop)
                if(!hashes.containsKey(sha)){hashes[sha]=result.size;result+=Output(file,member.name,member.mime,"Cosplays",listOf(member.id),member.name)}
                else{
                    // One exact physical file fulfils every logical member.
                    val at=hashes.getValue(sha)
                    require(at>=0);val old=result[at];result[at]=old.copy(memberIds=old.memberIds+member.id)
                }
                companionOutput(member,file)?.let{result+=it}
                continue
            }
            require(kind(member.mime)==MediaKind.ARCHIVE){"Flat Cosplay delivery requires verified original photos/videos or an intact supported archive of those originals"}
            val folder=File(directory,"expanded-"+member.id)
            require(folder.canonicalFile==folder.absoluteFile&&(folder.isDirectory||folder.mkdirs()))
            var count=0;var photos=0;var videos=0
            val archiveMetadata=JSONObject(member.metadata)
            val password=opt(archiveMetadata,"publisherArchivePassword")?:opt(meta(source),"archivePassword")
            fun archiveMime(name:String)=mime("https://archive.invalid/"+URI(null,null,"/"+name.substringAfterLast('/'),null).rawPath.trimStart('/'))
            NexusDownloadV11ArchiveTransport.extract(file,folder,password,stop,{name->
                val observed=archiveMime(name)
                observed!=null&&(observed.startsWith("video/")||observed.startsWith("image/"))
            }){entry->
                val name=entry.originalPath.replace('\\','/')
                val m=checkNotNull(archiveMime(name))
                val id=digest(member.id+"\n"+name)
                val outputName=filename(name.substringAfterLast('/').substringBeforeLast('.'),id,extension(m,"https://archive.invalid/"+URI(null,null,"/"+name.substringAfterLast('/'),null).rawPath.trimStart('/')))
                val target=File(folder,outputName);val part=entry.file
                val prefix=part.inputStream().use{it.readNBytes(AdaptiveProviderTransport.PROBE_BYTES)}
                OriginalPayloadVerifier.verifyArchiveMember(kind(m),part.length(),entry.bytes,prefix,prefix.size)
                if(m.startsWith("image/")){
                    val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                    android.graphics.BitmapFactory.decodeFile(part.path,bounds)
                    require(bounds.outWidth>0&&bounds.outHeight>0)
                    android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(part)){decoder,_,_->
                        decoder.allocator=android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setOnPartialImageListener{false}
                        decoder.setTargetSampleSize(Integer.highestOneBit((maxOf(bounds.outWidth,bounds.outHeight)/512).coerceAtLeast(1)))
                    }.recycle();photos++
                }else{verifyVideo(part,null);videos++}
                count++
                val sha=entry.sha256
                if(!hashes.containsKey(sha)){
                    hashes[sha]=result.size
                    if(target.exists())require(target.delete())
                    atomically(part,target)
                    result+=Output(target,outputName,m,"Cosplays",listOf(member.id),outputName)
                }else{
                    val at=hashes.getValue(sha)
                    val old=result[at];result[at]=old.copy(memberIds=(old.memberIds+member.id).distinct())
                }
            }
            logicalPhotos+=photos;logicalVideos+=videos
            val metadata=JSONObject(member.metadata)
            require(count>0&&(!metadata.has("expectedArchivePhotos")||metadata.getInt("expectedArchivePhotos")==photos)){"Original set archive does not contain its declared photographs"}
            if(work.members.size==1){
                require((!expected.has("expectedPhotoCount")||expected.getInt("expectedPhotoCount")==photos)&&
                    (!expected.has("expectedVideoCount")||expected.getInt("expectedVideoCount")==videos)&&
                    (!expected.has("expectedTotal")||expected.getInt("expectedTotal")==count)){"Original set archive differs from its declared membership"}
            }
        }
        require(result.isNotEmpty()&&result.flatMap(Output::memberIds).toSet()==work.members.map(Member::id).toSet()){"Cosplay source membership is incomplete"}
        if(work.members.any{kind(it.mime)==MediaKind.ARCHIVE}){
            val photos=result.count{it.mime.startsWith("image/")}
            val videos=result.count{it.mime.startsWith("video/")}
            // The source may count each logical attachment or each unique
            // original. Both are verified, and exact SHA equality is the
            // only reason a logical attachment has no second physical file.
            fun reconciles(key:String,unique:Long,logical:Long)=!expected.has(key)||
                expected.getLong(key).let{it==unique||it==logical}
            require(reconciles("expectedPhotoCount",photos.toLong(),logicalPhotos)&&
                reconciles("expectedVideoCount",videos.toLong(),logicalVideos)&&
                reconciles("expectedTotal",photos.toLong()+videos,logicalPhotos+logicalVideos)){
                "Mixed source originals and archive members do not reconcile the declared set inventory"
            }
        }
        return result
    }
}
