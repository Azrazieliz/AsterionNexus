package com.asterion.nexus

import android.content.Context
import com.asterion.nexus.NexusDownloadV11Contract.Source
import com.asterion.nexus.NexusDownloadV11Contract.Work
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Output
import com.asterion.nexus.NexusDownloadV11Contract.Page
import com.asterion.nexus.NexusDownloadV11Contract.Scope
import com.azrael.pixivdumpsync.ChapterScraper
import com.azrael.pixivdumpsync.BookEntryPolicy
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryListing
import com.azrael.galleryflow.AdaptiveFileFormat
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
import java.net.URI
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream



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
        val processed=page.works.map{work->
            active(stop)
            work to if(NexusDownloadPublisherAccess.blocks(work))listOf(work) else when(source.module){
                "Books"->listOf(bookInventory(context,source,work,stop))
                "Audio"->recordings(source,work)
                "Games","3D Assets"->listOf(packageInventory(source,work))
                else->listOf(work)
            }
        }
        val works=processed.flatMap{it.second}
        val completed=works.filter{it.completeInventory}.flatMap{
            val m=metadata(it.metadata)
            listOf(m.optString("workUrl"),m.optString("catalogueLocator"),m.optString("volumeSourceSelection")).filter(String::isNotBlank)
        }.toSet()
        val failed=processed.filter{(raw,converted)->raw.completeInventory&&
            !(source.module=="Audio"&&excludedAudioWork(source,raw))&&
            (converted.isEmpty()||converted.any{!it.completeInventory})}.map{it.first}
        val resolved=NexusDownloadV11Web.acceptSpecialistCompletion(page.copy(works=works.distinctBy{it.id}),completed)
        return NexusDownloadV11Web.reopenSpecialistFailures(resolved,failed)
    }

    /** Exact source-declared related works only. A citation or generic
     * recommendation is not a sequel or an adaptation, and album/game
     * soundtrack links never authorize acquiring external music. */
    data class RelatedTarget(val relation:String,val address:String,val module:String,
                             val title:String,val evidence:JSONObject)
    data class RelatedDiscovery(val source:Source,val page:Page)
    fun relatedTargets(work:Work):List<RelatedTarget>{
        if(work.module !in setOf("Books","Games"))return emptyList()
        val rows=metadata(work.metadata).optJSONArray("related")?:JSONArray()
        val parent=metadata(work.metadata).optString("workUrl")
        if(parent.isBlank())return emptyList()
        val acceptable=setOf("sequel","prequel","spinOff","adaptation","adaptationOf","isBasedOn")
        return (0 until rows.length()).mapNotNull{i->
            val row=rows.optJSONObject(i)?:return@mapNotNull null
            val relation=row.optString("relation")
            if(relation !in acceptable||row.optString("sourceWorkUrl")!=parent)return@mapNotNull null
            val url=row.optString("url")
            val target=runCatching{URI(url)}.getOrNull()?.takeIf{
                it.scheme in setOf("https","http")&&!it.host.isNullOrBlank()&&it.userInfo==null&&it.fragment==null
            }?:return@mapNotNull null
            if(target.toASCIIString()==parent)return@mapNotNull null
            val types=row.optJSONArray("types")?.let{a->(0 until a.length()).map{a.optString(it)}.toSet()}.orEmpty()
            val modules=buildList{
                if(types.any{it in setOf("VideoGame","Game")})add("Games")
                if(types.any{it in setOf("Book","ComicStory","ComicIssue","GraphicNovel","Manuscript","Novel","PublicationVolume")})add("Books")
                if(types.any{it in setOf("ThreeDModel","3DModel")})add("3D Assets")
            }
            // Arbitrary/ambiguous video and recording relations remain linked
            // metadata only; they do not prove a receiving module.
            val module=modules.singleOrNull()?:return@mapNotNull null
            if(work.module=="Games"&&module!="Games")return@mapNotNull null
            RelatedTarget(relation,target.toASCIIString(),module,row.optString("title").ifBlank{target.host},
                JSONObject(row.toString()).put("sourceWorkIdentity",work.identity).put("sourceEdition",work.edition))
        }.distinctBy{it.module+"\n"+it.address}
    }
    /** A related work can establish the reverse relationship even when
     * the original publisher never linked to it. Require the candidate's
     * actual selected work and typed reference to the exact original URL. */
    internal fun reverseBookTarget(origin:Work,candidate:Work):RelatedTarget?{
        if(origin.module!="Books"||candidate.module!="Books")return null
        val base=metadata(origin.metadata).optString("workUrl")
        val facts=metadata(candidate.metadata);val url=facts.optString("workUrl")
        if(!GalleryListing.retainable(base)||!GalleryListing.retainable(url)||AdaptiveProviderUrl.sameSelection(url,base))return null
        val identity=facts.optJSONObject("selectedBookIdentity")?:return null
        if(identity.optString("schema")!="nexus.selected-book-identity/1"||!AdaptiveProviderUrl.sameSelection(url,identity.optString("workUrl")))return null
        val reverse=relatedTargets(candidate).filter{it.module=="Books"&&AdaptiveProviderUrl.sameSelection(base,it.address)}.singleOrNull()?:return null
        val relation=when(reverse.relation){
            "sequel"->"prequel";"prequel"->"sequel";"adaptation"->"adaptationOf"
            "adaptationOf","isBasedOn"->"adaptation";"spinOff"->"spinOff";else->return null
        }
        val evidence=JSONObject().put("relation",relation).put("url",url).put("sourceWorkUrl",base)
            .put("sourceWorkIdentity",origin.identity).put("sourceEdition",origin.edition)
            .put("independentReverse",reverse.evidence).put("candidateIdentity",identity)
        return RelatedTarget(relation,url,"Books",candidate.title,evidence)
    }
    fun discoverReverseBooks(context:Context,origin:Work,query:String,cursor:Long,stop:()->Boolean):Pair<List<RelatedTarget>,Long?>{
        val page=com.azrael.pixivdumpsync.KeywordSources.generalWeb(context,query,cursor,"bing")
        val found=linkedMapOf<String,RelatedTarget>()
        for(hit in page.hits){
            active(stop)
            val url=com.azrael.pixivdumpsync.KeywordSources.generalPublisherUrl(hit.url)?.takeIf{GalleryListing.retainable(it)}?:continue
            val source=Source(key("work-source\u0000Books\u0000"+url),url,hit.title.ifBlank{origin.title},"Books",
                metadata=JSONObject().put("transient",true).put("oneOff",true).put("exactWorkUrl",url).put("workUrl",url).toString())
            val raw=try{NexusDownloadV11Web.discover(context,source,Scope.OBJECTIVE,null,url,stop)}
                catch(e:InterruptedIOException){throw e}
                catch(e:java.util.concurrent.CancellationException){throw e}
                catch(e:Exception){active(stop);continue}
            val actual=raw.works.singleOrNull{AdaptiveProviderUrl.sameSelection(url,metadata(it.metadata).optString("workUrl"))}?:continue
            val target=reverseBookTarget(origin,actual)?:continue
            found[target.address]=target
        }
        return found.values.toList() to (page.nextFirst?:cursor.takeIf{page.incomplete})
    }
    fun resolveRelated(context:Context,origin:Work,target:RelatedTarget,stop:()->Boolean):RelatedDiscovery=
        resolveRelated(context,origin,target,null,stop)
    fun resolveRelated(context:Context,origin:Work,target:RelatedTarget,cursor:String?,stop:()->Boolean):RelatedDiscovery{
        val reverse=target.evidence.has("independentReverse")
        val actual=relatedTargets(origin).singleOrNull{
            it.address==target.address&&it.module==target.module&&it.relation==target.relation
        }?:target.takeIf{reverse&&it.module=="Books"&&it.evidence.optString("sourceWorkIdentity")==origin.identity&&
            it.evidence.optString("sourceEdition")==origin.edition&&it.evidence.optString("sourceWorkUrl")==metadata(origin.metadata).optString("workUrl")}
            ?:error("The exact source relationship is no longer available")
        active(stop)
        val evidence=p.copy(actual.evidence)
        val source=Source(key("work-source\u0000${actual.module}\u0000${actual.address}"),actual.address,actual.title,actual.module,
            method="adaptive",metadata=JSONObject().put("transient",true).put("oneOff",true).put("autonomous",true)
                .put("relatedSource",evidence).put("exactWorkUrl",actual.address).put("workUrl",actual.address).apply{
                    if(actual.module=="Books"){
                        evidence.optString("language").takeIf{it.isNotBlank()}?.let{put("language",it)}
                        val types=evidence.optJSONArray("types")?.let{a->(0 until a.length()).map(a::optString)}.orEmpty()
                        when{
                            types.any{it in setOf("ComicStory","ComicIssue","GraphicNovel")}->put("bookFormat","illustrated")
                            NovelEpubParser.supportedSeries(actual.address)->put("bookFormat","written")
                        }
                    }
                }.toString())
        val raw=NexusDownloadV11Web.discover(context,source,Scope.OBJECTIVE,cursor,actual.address,stop)
        val exact=raw.works.filter{candidate->
            AdaptiveProviderUrl.sameSelection(target.address,metadata(candidate.metadata).optString("workUrl"))
        }.filter{candidate->
            // Revalidate the actual selected work at acquisition time.
            !reverse||reverseBookTarget(origin,candidate)?.let{it.relation==target.relation&&it.address==target.address}==true
        }.map{candidate->
            val bound=when(target.module){
                "Books"->bookInventory(context,source,candidate,stop)
                else->packageInventory(source,candidate)
            }
            val facts=metadata(bound.metadata).put("verifiedRelatedSource",evidence)
                .put("relatedFromWorkId",origin.id).put("relatedFromEdition",origin.edition)
            bound.copy(explicit=false,required=target.module=="Books",metadata=facts.toString())
        }
        // A declared target relation authorizes exact discovery only. No
        // new Game enters acquisition by virtue of the related Book.
        return RelatedDiscovery(source,NexusDownloadV11Web.acceptSpecialistCompletion(raw.copy(works=exact),
            exact.filter{it.completeInventory}.map{target.address}.toSet()))
    }

    private fun cards(source:Source,cursor:String?,query:String?,stop:()->Boolean):Page{
        active(stop)
        val page=cursor?.toIntOrNull()?.takeIf{it>0}?:1
        val rows=com.azrael.pixivdumpsync.KoikatsuCards.bepisCatalogue(page,query)
        active(stop)
        val works=rows.distinctBy{it.page}.map{card->
            val identity="bepis:"+card.page.substringAfterLast('/')
            val member=Member(key(identity),card.download,clean(card.name)+".png","image/png",bytes=card.originalBytes,
                metadata=JSONObject().put("assetKind","koikatsu-card").put("sourcePage",card.page)
                    .apply{card.originalBytes?.let{put("sourceExtentBytes",it);put("sourceExtentEvidence","publisher-byte-field")}}.toString())
            Work(key(source.id+"|"+identity),source.id,"3D Assets",card.name,identity,"original-card",listOf(member),true,
                JSONObject().put("destinationCategory","assets").put("assetKind","character").put("format","koikatsu-card")
                    .put("author",card.author).put("workUrl",card.page).put("preview",card.preview?:"")
                    .put("renderingVerified",false).put("storageCostKnown",card.originalBytes!=null)
                    .apply{card.originalBytes?.let{put("declaredOriginalBytes",it)}}.toString(),kind="character")
        }
        // The current page is only the observed catalogue window; the next
        // engine slice discovers further history rather than a fixed three pages.
        return Page(works,if(rows.isEmpty())null else Math.addExact(page,1).toString(),rows.isEmpty())
    }

    /** Exact title address is stable across catalogue/reader roster changes.
     * Source authority still scopes the database work ID. No title-only,
     * author-only or fuzzy cross-site equivalence is introduced. */
    private fun canonicalTitleAddress(address:String):String{
        val uri=URI(address)
        require(uri.scheme.equals("https",true)&&uri.userInfo==null&&uri.fragment==null&&!uri.host.isNullOrBlank()&&uri.port in setOf(-1,443))
        return "https://"+uri.host.lowercase(Locale.ROOT).removePrefix("www.")+
            uri.rawPath.orEmpty().trimEnd('/').ifBlank{"/"}+(uri.rawQuery?.let{"?"+it}?:"")
    }
    internal fun stableBookTitle(work:Work,source:Source,address:String,mode:String):Work{
        require(work.module=="Books"&&mode in setOf("written","illustrated"))
        val m=metadata(work.metadata);val site=metadata(source.metadata)
        fun declared(key:String)=m.optString(key,site.optString(key)).trim()
        val kind=declared("bookKind").lowercase(Locale.ROOT).replace(Regex("[^a-z]"),"")
        val publicationKind=when(kind){"ln","lightnovel"->"light-novel";"wn","webnovel"->"web-novel";else->kind.ifBlank{mode}}
        val language=declared("language").lowercase(Locale.ROOT).let{
            if(it=="english")"en" else it.ifBlank{"und"}
        }
        val translation=declared("translationEdition")
        val edition=declared("bookEdition")
        val translator=declared("translator")
        val exact=canonicalTitleAddress(address)
        val titleIdentity=key("book-title/1\n"+exact+"\n"+publicationKind)
        val stableEdition=key(JSONObject().put("title",titleIdentity).put("language",language)
            .put("translationEdition",translation).put("bookEdition",edition).put("translator",translator).toString())
        m.put("stableEdition",stableEdition).put("stableEditionEvidence",JSONObject()
            .put("schema","nexus.source-book-edition/1").put("sourceTitleUrl",exact)
            .put("publicationKind",publicationKind).put("language",language)
            .put("translationEdition",translation).put("bookEdition",edition).put("translator",translator))
            .put("publisherWorkIdentity",m.optString("publisherWorkIdentity",work.identity))
        return work.copy(id=key(source.id+"\n"+titleIdentity+"\n"+stableEdition),identity=titleIdentity,
            edition=stableEdition,metadata=m.toString())
    }

    private fun completeBookRoster(work:Work):Work{
        require(work.completeInventory&&work.members.isNotEmpty())
        val data=metadata(work.metadata)
        if(!data.has("stableEdition"))return work
        val roster=JSONArray(work.members.map{member->
            val source=metadata(member.metadata)
            JSONObject().put("memberId",member.id).put("sourceUrl",member.url)
                .put("sourceRevision",source.optString("sourceRevision")).put("version",source.optString("version"))
                .put("method",member.method).put("sourceSha256",member.sha256?:JSONObject.NULL)
                .put("sourceBytes",member.bytes?:JSONObject.NULL)
        })
        return work.copy(metadata=data.put("orderedMemberRoster",roster).put("completeRoster",true).toString())
    }

    private fun english(raw:String)=raw.trim().lowercase(Locale.ROOT).let{it in setOf("en","eng","english")||it.startsWith("en-")}
    private fun publicationKind(raw:String)=raw.lowercase(Locale.ROOT).replace(Regex("[^a-z]"),"").let{
        when(it){"ln","lightnovel"->"light-novel";"wn","webnovel"->"web-novel";else->it}
    }
    private fun translationRows(data:JSONObject)=data.optJSONArray("related")?.let{a->
        (0 until a.length()).mapNotNull(a::optJSONObject).filter{it.optString("relation") in setOf("workTranslation","translationOfWork")}
    }.orEmpty()
    internal fun matchingEnglishVariant(origin:JSONObject,claim:JSONObject,actual:JSONObject):Boolean{
        val address=origin.optString("workUrl")
        val variant=actual.optString("workUrl")
        val kind=publicationKind(origin.optString("bookKind"))
        // A reciprocal explicitly publisher-declared translation with
        // exact distinct work kind and edition is stronger than similarity
        // of title/number, hreflang, or a translated catalogue interface.
        // Never splice a web novel with its light-novel adaptation.
        if(address.isBlank()||variant.isBlank()||kind.isBlank()||origin.optString("bookEdition").isBlank()||
            claim.optString("sourceWorkUrl")!=address||!AdaptiveProviderUrl.sameSelection(variant,claim.optString("url"))||
            !english(actual.optString("language"))||publicationKind(actual.optString("bookKind"))!=kind||
            actual.optString("bookEdition")!=origin.optString("bookEdition"))return false
        if(claim.optString("language").isNotBlank()&&!english(claim.optString("language")))return false
        if(claim.optString("relation")=="independently-matched-translation")return NexusDownloadV11BookOrigin.independentClaim(origin,actual)?.let{NexusCorpusProtocol.same(it,claim)}==true
        val inverse=if(claim.optString("relation")=="workTranslation")"translationOfWork" else if(claim.optString("relation")=="translationOfWork")"workTranslation" else return false
        return translationRows(actual).any{row->row.optString("relation")==inverse&&row.optString("sourceWorkUrl")==variant&&
            AdaptiveProviderUrl.sameSelection(address,row.optString("url"))}
    }
    /** Positive original publisher relationship authorizes studying its
     * complete source edition, even if the translation publisher omitted
     * the backlink. It is deliberately NOT donor chapter correspondence.
     * A contradictory declared original, different edition/kind, or
     * uncertain source language remains unresolved. */
    internal fun matchingOriginalReverse(origin:JSONObject,claim:JSONObject,actual:JSONObject):Boolean{
        val address=origin.optString("workUrl");val selected=actual.optString("workUrl")
        val kind=publicationKind(origin.optString("bookKind"))
        val sourceLanguage=NexusDownloadV11BookLanguage.language(origin.optString("language"))
        if(!GalleryListing.retainable(address)||!GalleryListing.retainable(selected)||AdaptiveProviderUrl.sameSelection(address,selected)||
            kind.isBlank()||kind!=publicationKind(actual.optString("bookKind"))||origin.optString("bookEdition").isBlank()||
            origin.optString("bookEdition")!=actual.optString("bookEdition")||origin.optString("bookFormat") !in setOf("written","illustrated")||
            origin.optString("bookFormat")!=actual.optString("bookFormat")||!english(actual.optString("language"))||
            sourceLanguage !in setOf("ja","ko","zh","en")||sourceLanguage=="en"&&!NexusDownloadV11BookOrigin.originalEnglish(origin)||
            origin.optJSONObject("publisherBookOrigin")?.optString("state") in setOf("conflicting","translation-or-source-language-different"))return false
        if(claim.optString("relation")!="workTranslation"||claim.optString("sourceWorkUrl")!=address||
            !AdaptiveProviderUrl.sameSelection(selected,claim.optString("url"))||
            claim.optString("language").isNotBlank()&&!english(claim.optString("language")))return false
        val declarations=translationRows(actual).filter{it.optString("relation")=="translationOfWork"}
        return declarations.all{row->row.optString("sourceWorkUrl")==selected&&AdaptiveProviderUrl.sameSelection(address,row.optString("url"))&&
            NexusDownloadV11BookLanguage.language(row.optString("language"))?.let{it==sourceLanguage}!=false}
    }
    /** Discover a publisher-attested English edition before fetching any
     * source originals. An uncertain/incomplete candidate never replaces a
     * known complete source; ordinary verified conversion can still proceed.
     * Each target uses its own publisher authority and retrieval method. */
    private fun preferEnglish(c:Context,source:Source,origin:Work,stop:()->Boolean,
                              seed:Pair<NexusDownloadV11BookCoverage.Donor,NexusDownloadV11BookCoverage.Plan>?=null):Work{
        val data=metadata(origin.metadata)
        val base=seed?.first?.work?:origin
        val baseSource=seed?.first?.source?:source
        if(seed==null){
            if(NexusDownloadV11BookOrigin.originalEnglish(data))return origin.copy(metadata=data
                .put("bookPublisherOriginAudit","publisher-original-english").toString())
            if(NexusDownloadV11BookOrigin.declaredEnglish(data)||NexusDownloadV11BookOrigin.previousEnglishObservation(c,data))
                return compareSelectedEnglish(c,source,origin,stop)
        }
        // A locally complete translated catalogue may omit source chapters.
        // Do not let it replace an unverified or incomplete original roster.
        if(!origin.completeInventory)return origin
        var best:Pair<Pair<Work,Source>,Pair<JSONObject,NexusDownloadV11BookCoverage.Plan>>?=null
        val donors=linkedMapOf<String,Pair<NexusDownloadV11BookCoverage.Donor,NexusDownloadV11BookCoverage.Plan>>()
        seed?.let{(donor,plan)->donors[donor.source.id]=donor to plan
            best=(donor.work to donor.source) to (donor.claim to plan)}
        fun remember(work:Work,source:Source,claim:JSONObject,plan:NexusDownloadV11BookCoverage.Plan){
            if(plan.originalUnits>0&&plan.donorIds.isNotEmpty())
                donors.putIfAbsent(source.id,NexusDownloadV11BookCoverage.Donor(work,source,claim) to plan)
            if(best==null||plan.donorIds.size>checkNotNull(best).second.second.donorIds.size)
                best=(work to source) to (claim to plan)
        }
        fun completeEnglish():Boolean{
            if(best?.second?.second?.let{it.originalUnits>0&&it.englishUnits==it.originalUnits}==true)return true
            return NexusDownloadV11BookCoverage.complementaryComplete(donors.values.map{it.second})
        }
        for(declared in translationRows(data).filter{row->
            row.optString("language").isBlank()||english(row.optString("language"))
        }){
            active(stop)
            val url=declared.optString("url")
            if(!GalleryListing.retainable(url)||AdaptiveProviderUrl.sameSelection(data.optString("workUrl"),url)||
                seed?.first?.work?.let{AdaptiveProviderUrl.sameSelection(metadata(it.metadata).optString("workUrl"),url)}==true)continue
            val variantSource=Source(key("book-english-origin\u0000"+url),url,declared.optString("title").ifBlank{origin.title},"Books",
                metadata=JSONObject().put("transient",true).put("oneOff",true).put("workUrl",url).toString())
            val selected=try{
                val raw=NexusDownloadV11Web.discover(c,variantSource,Scope.OBJECTIVE,null,url,stop).works.singleOrNull{candidate->
                    AdaptiveProviderUrl.sameSelection(metadata(candidate.metadata).optString("workUrl"),url)
                }?:continue
                if(!matchingEnglishVariant(data,declared,metadata(raw.metadata)))continue
                bookInventory(c,variantSource,raw,stop,false)
            }catch(e:InterruptedIOException){throw e}
             catch(e:java.util.concurrent.CancellationException){throw e}
             catch(e:Exception){active(stop);continue}
            val actual=metadata(selected.metadata)
            if(!selected.completeInventory||selected.members.isEmpty()||!matchingEnglishVariant(data,declared,actual))continue
            val originFormat=data.optString("bookFormat")
            val targetFormat=actual.optString("bookFormat").ifBlank{
                if(selected.members.all{ext(it.name) in setOf("epub","txt")||NexusDownloadV11WrittenProse.matches(it.name,it.mime)})"written" else if(selected.members.all{ext(it.name) in setOf("zip","cbz")})"illustrated" else ""
            }
            if(targetFormat !in setOf("written","illustrated")||originFormat.isNotBlank()&&originFormat!=targetFormat)continue
            val plan=NexusDownloadV11BookCoverage.plan(origin,selected)?.takeIf{it.donorIds.isNotEmpty()||it.coverage.optBoolean("archiveComparisonRequired")}?:continue
            remember(selected,variantSource,declared,plan)
            if(completeEnglish())break
        }
        // A publisher need not declare an existing independent English
        // edition. Query the public index and inspect actual candidate
        // editions, then reuse only source-anchored chapter/page slots.
        if(!completeEnglish()){
            val observed=HashSet<String>()
            fun inspectEnglish(url:String,title:String):JSONObject?{
                if(!GalleryListing.retainable(url)||AdaptiveProviderUrl.sameSelection(data.optString("workUrl"),url)||
                    seed?.first?.work?.let{AdaptiveProviderUrl.sameSelection(metadata(it.metadata).optString("workUrl"),url)}==true||
                    !observed.add(url))return null
                active(stop)
                val variantSource=Source(key("book-english-origin\u0000"+url),url,title.ifBlank{origin.title},"Books",
                    metadata=JSONObject().put("transient",true).put("oneOff",true).put("workUrl",url).toString())
                return try{
                    val raw=NexusDownloadV11Web.discover(c,variantSource,Scope.OBJECTIVE,null,url,stop).works.singleOrNull{
                        AdaptiveProviderUrl.sameSelection(metadata(it.metadata).optString("workUrl"),url)
                    }?:return null
                    val candidate=bookInventory(c,variantSource,raw,stop,false)
                    val actual=metadata(candidate.metadata)
                    val claim=NexusDownloadV11BookOrigin.independentClaim(data,actual)?:return null
                    if(!candidate.completeInventory||candidate.members.isEmpty())return null
                    val plan=NexusDownloadV11BookCoverage.plan(origin,candidate)?.takeIf{it.donorIds.isNotEmpty()||it.coverage.optBoolean("archiveComparisonRequired")}?:return null
                    remember(candidate,variantSource,claim,plan)
                    JSONObject().put("publisherUrl",url).put("independentEditionIdentity",claim)
                        .put("observedEnglishMemberCount",candidate.members.size)
                }catch(e:InterruptedIOException){throw e}
                 catch(e:java.util.concurrent.CancellationException){throw e}
                 catch(e:Exception){active(stop);null}
            }
            val search=NexusDownloadV11BookOrigin.search(c,origin,stop,englishTarget=true,inspect=::inspectEnglish)
            search.optJSONArray("observedOriginalCandidates")?.let{rows->
                for(i in 0 until rows.length()){
                    if(completeEnglish())break
                    inspectEnglish(rows.getJSONObject(i).optString("publisherUrl"),origin.title)
                }
            }
            // Do not fetch/translate a complete foreign source while an
            // independently searched English catalogue still has known
            // advancing source-discovery pages. If the public index fails
            // or cannot advance, proceed with the exact source rather than
            // claim an unavailable search proved no English edition.
            if(!completeEnglish()&&best?.second?.second?.let{
                    it.coverage.optBoolean("archiveComparisonRequired")&&it.donorIds.isNotEmpty()}!=true&&
                search.optBoolean("advancingEnglishDiscovery"))
                return base.copy(completeInventory=false,metadata=metadata(base.metadata)
                    .put("englishSourceSearch",search).put("inventoryPending","Independent English edition discovery is still advancing").toString())
        }
        NexusDownloadV11BookCoverage.composeComplementary(base,baseSource,origin,source,donors.values.map{it.first})
            ?.let{return completeBookRoster(it)}
        val chosen=seed?.let{(donor,plan)->(donor.work to donor.source) to (donor.claim to plan)}?:best?:return origin.copy(metadata=data.put("bookPublisherOriginAudit",
            if(NexusDownloadV11BookLanguage.language(data.optString("language"))==null)"source-language-unresolved"else "foreign-source-observed").toString())
        val (selected,variantSource)=chosen.first
        val (declared,plan)=chosen.second
        return completeBookRoster(NexusDownloadV11BookCoverage.compose(base,baseSource,origin,source,selected,variantSource,declared,plan))
    }
    /** An English source may be the registered and selected edition. If it
     * explicitly declares a foreign original, compare that actual original
     * census too, rather than calling the English site's own roster complete. */
    private fun compareSelectedEnglish(c:Context,source:Source,englishWork:Work,stop:()->Boolean):Work{
        val data=metadata(englishWork.metadata)
        val exactEnglish=NexusDownloadV11BookOrigin.exactPriorEnglish(c,englishWork)
        if(NexusDownloadV11BookLanguage.language(data.optString("language"))==null){
            if(NexusDownloadV11BookOrigin.declaredEnglish(data))data.put("language","en")
            else if(exactEnglish!=null)data.put("language","en").put("englishLanguageObservedFromExactSource",exactEnglish)
        }
        val selectedEnglish=englishWork.copy(metadata=data.toString())
        val declaredOriginals=translationRows(data).filter{it.optString("relation")=="translationOfWork"}
        val originals=declaredOriginals.groupBy{it.optString("url")}.mapNotNull{(_,rows)->
            val languages=rows.mapNotNull{NexusDownloadV11BookLanguage.language(it.optString("language"))}.distinct()
            val editions=rows.map{it.optString("bookEdition")}.filter(String::isNotBlank).distinct()
            if(languages.size>1||editions.size>1)null else rows.maxByOrNull{it.length()}
        }
        if(NexusDownloadV11BookOrigin.originalEnglish(data))return selectedEnglish.copy(metadata=data
            .put("bookPublisherOriginAudit","publisher-original-english").toString())
        fun pending(reason:String,search:JSONObject?=null)=selectedEnglish.copy(completeInventory=false,metadata=JSONObject(data.toString())
            .put("bookPublisherOriginAudit","english-origin-unresolved").put("inventoryPending",reason).apply{
                search?.let{put("originalSourceSearch",it)}
            }.toString())
        var best:Triple<Work,Source,Pair<JSONObject,NexusDownloadV11BookCoverage.Plan>>?=null
        val qualifiedOriginals=linkedSetOf<String>()
        val observed=HashSet<String>()
        fun admit(original:Work,originalSource:Source):JSONObject?{
            val meta=metadata(original.metadata);val url=meta.optString("workUrl")
            val declared=translationRows(meta).filter{row->matchingEnglishVariant(meta,row,data)||matchingOriginalReverse(meta,row,data)}
            if(declared.size>1)return null
            val claim=declared.singleOrNull()?:NexusDownloadV11BookOrigin.independentClaim(meta,data)?:return null
            val donorAuthority=matchingEnglishVariant(meta,claim,data)
            val independent=claim.optString("relation")=="independently-matched-translation"
            val reverse=matchingOriginalReverse(meta,claim,data)
            if(original.completeInventory){
                val plan=(if(donorAuthority)NexusDownloadV11BookCoverage.plan(original,selectedEnglish)else null)
                    ?:if(reverse)NexusDownloadV11BookCoverage.originalOnlyPlan(original,selectedEnglish)else null
                if(plan!=null){
                    qualifiedOriginals+=url
                    if(best==null||plan.donorIds.size>checkNotNull(best).third.second.donorIds.size)
                        best=Triple(original,originalSource,claim to plan)
                }
            }
            return JSONObject().put("publisherUrl",url).put("publisherReverseRelation",claim)
                .put("observedOriginalInventory",original.completeInventory).put("observedOriginalMemberCount",original.members.size)
                .put("reciprocalEnglishAuthority",donorAuthority&&!independent)
                .put("independentlyMatchedEnglishAuthority",donorAuthority&&independent)
                .put("originalPublisherSourceAuthority",reverse||donorAuthority)
        }
        fun inspect(url:String,title:String):JSONObject?{
            if(!GalleryListing.retainable(url)||AdaptiveProviderUrl.sameSelection(data.optString("workUrl"),url)||!observed.add(url))return null
            active(stop)
            val originalSource=Source(key("book-original-origin\u0000"+url),url,title.ifBlank{englishWork.title},"Books",
                metadata=JSONObject().put("transient",true).put("oneOff",true).put("workUrl",url).toString())
            return try{
                val raw=NexusDownloadV11Web.discover(c,originalSource,Scope.OBJECTIVE,null,url,stop).works.singleOrNull{
                    AdaptiveProviderUrl.sameSelection(metadata(it.metadata).optString("workUrl"),url)
                }?:return null
                val original=bookInventory(c,originalSource,raw,stop,false)
                // Never accept a related title substituted by an adapter.
                if(!AdaptiveProviderUrl.sameSelection(url,metadata(original.metadata).optString("workUrl")))return null
                admit(original,originalSource)
            }catch(e:InterruptedIOException){throw e}
             catch(e:java.util.concurrent.CancellationException){throw e}
             catch(e:Exception){active(stop);null}
        }
        for(reference in originals){
            active(stop);inspect(reference.optString("url"),reference.optString("title"))
            if(qualifiedOriginals.size>1)return pending("Multiple distinct original publisher editions require exact reconciliation")
        }
        var search:JSONObject?=null
        if(best==null){
            search=NexusDownloadV11BookOrigin.search(c,selectedEnglish,stop){url,hitTitle->inspect(url,hitTitle)}
            // Earlier positive publisher-source leads are durable discovery
            // observations, not archive authority. Reopen their actual
            // current source roster before acquisition, including leads
            // whose publisher continuation was previously unavailable.
            search.optJSONArray("observedOriginalCandidates")?.let{rows->
                for(i in 0 until rows.length()){
                    active(stop)
                    val lead=rows.getJSONObject(i)
                    inspect(lead.optString("publisherUrl"),englishWork.title)
                }
            }
        }
        if(qualifiedOriginals.size>1)return pending("Multiple distinct original publisher editions require exact reconciliation",search)
        val selected=best?:return pending("Original publisher chapter inventory and exact source edition remain unresolved",search)
        val (claim,coverage)=selected.third
        // The directly selected English title remains the durable Gallery/
        // Download identity. Once its original is independently verified,
        // search other matching English editions for the missing chapters
        // instead of immediately translating every hole in the selected donor.
        if(coverage.originalUnits>0&&coverage.englishUnits<coverage.originalUnits&&
            !coverage.coverage.optBoolean("originalSourceOnly")&&!coverage.coverage.optBoolean("archiveComparisonRequired")&&
            NexusDownloadV11Specialist.matchingEnglishVariant(metadata(selected.first.metadata),claim,data)){
            return preferEnglish(c,selected.second,selected.first,stop,
                NexusDownloadV11BookCoverage.Donor(selectedEnglish,source,claim) to coverage)
        }
        return completeBookRoster(NexusDownloadV11BookCoverage.compose(selectedEnglish,source,selected.first,selected.second,
            selectedEnglish,source,claim,coverage))
    }
    private fun bookInventory(c:Context,source:Source,work:Work,stop:()->Boolean,allowEnglish:Boolean=true):Work{
        val inventory=bookInventoryOriginal(c,source,work,stop)
        return if(allowEnglish)preferEnglish(c,source,inventory,stop)else inventory
    }

    private fun bookInventoryOriginal(c:Context,source:Source,work:Work,stop:()->Boolean):Work{
        val m=metadata(work.metadata);val site=metadata(source.metadata)
        val address=m.optString("workUrl")
        val mode=m.optString("bookFormat",site.optString("bookFormat")).lowercase(Locale.ROOT).ifBlank{
            when{
                NovelEpubParser.supportedSeries(address)->"written"
                BookEntryPolicy.series(address)->"illustrated"
                work.members.isNotEmpty()&&work.members.all{ext(it.name) in setOf("epub","txt")||
                    NexusDownloadV11WrittenProse.matches(it.name,it.mime)}->"written"
                work.members.isNotEmpty()&&work.members.all{ext(it.name) in setOf("zip","cbz")}->"illustrated"
                else->""
            }
        }
        val publicationKind=m.optString("bookKind",site.optString("bookKind"))
        if(mode in setOf("written","illustrated"))m.put("bookFormat",mode)
        val inferred=if(mode=="written"||work.members.any{ext(it.name)=="epub"})"books"
            else if(mode=="illustrated"||work.members.any{ext(it.name) in setOf("zip","cbz")})"comics" else "books"
        m.put("destinationCategory",inferred)
        // Distinct WN and LN titles of the same name must not alias each other.
        val normalized=work.copy(identity=if(publicationKind.isBlank())work.identity else work.identity+"|book-kind:"+publicationKind,
            metadata=m.toString())
        // An explicitly described volume may be selected directly, but
        // belongs to its verified parent title inventory. Resolve only the
        // publisher's typed parent and require the complete part roster.
        val related=m.optJSONArray("related")?:JSONArray()
        val rows=(0 until related.length()).mapNotNull(related::optJSONObject)
        val volume=m.optString("volumeNumber")
        if(volume.isNotBlank()){
            val parent=rows.singleOrNull{r->
                r.optString("relation")=="isPartOf"&&r.optString("sourceWorkUrl")==address&&
                    r.optJSONArray("types")?.let{a->(0 until a.length()).any{a.optString(it)=="Book"}}==true
            }?.optString("url")
            if(!parent.isNullOrBlank()&&GalleryListing.retainable(parent)){
                return try{
                    val parentSource=if(AdaptiveProviderUrl.samePublisher(source.url,parent))source else
                        Source(key("book-title-origin\u0000"+parent),parent,work.title,"Books")
                    val exact=NexusDownloadV11Web.discover(c,parentSource,Scope.OBJECTIVE,null,parent,stop).works.singleOrNull{
                        AdaptiveProviderUrl.sameSelection(metadata(it.metadata).optString("workUrl"),parent)
                    }?:error("Parent book title inventory unavailable")
                    // Keep the initiating registered source's durable ownership
                    // identity, while the actual publisher's parent title
                    // determines the ordered edition. Its reciprocal hasPart
                    // must include the exact selected volume.
                    val assembled=volumeInventory(c,source,exact.copy(sourceId=source.id),address,stop)?:error("Parent book has no verified complete volume roster")
                    assembled.copy(metadata=metadata(assembled.metadata).put("volumeSourceSelection",address).toString())
                }catch(e:InterruptedIOException){throw e}
                catch(e:java.util.concurrent.CancellationException){throw e}
                catch(e:Exception){active(stop);normalized.copy(completeInventory=false,
                    metadata=m.put("inventoryPending",e.message.orEmpty().take(240)).toString())}
            }
            // One volume is not a complete title simply because its own
            // original EPUB/ZIP is intact. Keep this explicit selection
            // visible and recover the exact parent edition during discovery.
            return normalized.copy(completeInventory=false,metadata=m.put("inventoryPending","Selected volume lacks an exact publisher parent title").toString())
        }
        try{volumeInventory(c,source,normalized,null,stop)?.let{return it}}
        catch(e:InterruptedIOException){throw e}
        catch(e:java.util.concurrent.CancellationException){throw e}
        catch(e:Exception){active(stop);return normalized.copy(completeInventory=false,
            metadata=m.put("inventoryPending",e.message.orEmpty().take(240)).toString())}
        if(address.isBlank())return normalized.copy(completeInventory=false)
        val physical=work.members.filter{ext(it.name) in setOf("epub","zip","cbz","pdf","txt")||
            mode=="written"&&NexusDownloadV11WrittenProse.matches(it.name,it.mime)}
        if(physical.isNotEmpty()){
            val types=physical.map{ext(it.name)}.toSet()
            val supported=physical.size==work.members.size&&
                (types==setOf("pdf")&&physical.size==1||types==setOf("txt")&&physical.size==1||
                    types==setOf("epub")||types.all{it in setOf("zip","cbz")}||
                    mode=="written"&&physical.size==1&&NexusDownloadV11WrittenProse.matches(physical.single().name,physical.single().mime))
            return if(supported)normalized else normalized.copy(completeInventory=false,
                metadata=m.put("inventoryPending","Book original and companion/edition roster remains unresolved").toString())
        }
        if(mode !in setOf("written","illustrated"))return normalized.copy(completeInventory=false,
            metadata=m.put("inventoryPending","Publisher book classification and complete title inventory remain unresolved").toString())
        val stable=stableBookTitle(normalized,source,address,mode)
        return try{
            val entries=if(mode=="illustrated"){
                if(BookEntryPolicy.series(address))comic(c,stable,address,stop)
                else NexusDownloadV11AdaptiveIllustrated.inventory(c,source,stable,address,m.optString("language",site.optString("language")),stop)
            } else if(NovelEpubParser.supportedSeries(address))novel(c,source,stable,address,m.optString("language",site.optString("language")),stop)
                else NexusDownloadV11AdaptiveBook.inventory(c,source,stable,address,m.optString("language",site.optString("language")),stop)
            val facts=metadata(stable.metadata).put("bookFormat",mode).put("bookKind",publicationKind).put("seriesUrl",address)
                .put("inventorySource","exact-publisher-title")
            completeBookRoster(stable.copy(members=entries,completeInventory=true,metadata=facts.toString(),kind=mode))
        }catch(e:InterruptedIOException){throw e}
        catch(e:java.util.concurrent.CancellationException){throw e}
        catch(e:Exception){active(stop);stable.copy(completeInventory=false,
            metadata=metadata(stable.metadata).put("inventoryPending",e.message.orEmpty().take(240)).toString())}
    }

    /** Cross-source volumes require explicit parent edition and translated
     * identity plus matching child publisher identifier and volume position.
     * Same title, chapter numbers, URL patterns or filenames alone prove
     * nothing about narrative/translation compatibility. */
    internal fun crossSourceVolumeMatches(parent:JSONObject,declared:JSONObject,actual:JSONObject):Boolean{
        fun lang(raw:String)=raw.trim().lowercase(Locale.ROOT).let{if(it in setOf("english","eng"))"en" else it}
        val language=lang(parent.optString("language"))
        val edition=parent.optString("bookEdition")
        val translation=parent.optString("translationEdition")
        val translator=parent.optString("translator")
        val identity=declared.optString("identifier")
        val position=declared.optString("position",declared.optString("volumeNumber")).toBigDecimalOrNull()
        val actualPosition=actual.optString("position",actual.optString("volumeNumber")).toBigDecimalOrNull()
        return language.isNotBlank()&&language!="und"&&edition.isNotBlank()&&(translation.isNotBlank()||translator.isNotBlank())&&
            identity.isNotBlank()&&identity==actual.optString("publisherIdentity")&&
            position!=null&&actualPosition!=null&&position.compareTo(actualPosition)==0&&
            lang(declared.optString("language"))==language&&lang(actual.optString("language"))==language&&
            declared.optString("bookEdition")==edition&&actual.optString("bookEdition")==edition&&
            (translation.isBlank()||declared.optString("translationEdition")==translation&&actual.optString("translationEdition")==translation)&&
            (translator.isBlank()||declared.optString("translator")==translator&&actual.optString("translator")==translator)
    }

    /** A complete typed publisher hasPart roster is one book edition,
     * not a collection of independently completed volumes. All exact
     * related volume originals may resolve on another publisher only with
     * explicit shared edition, language, translation, identity and order
     * evidence. A title/number guess proves no membership. */
    private fun volumeInventory(c:Context,source:Source,work:Work,selectedVolume:String?,stop:()->Boolean):Work?{
        val m=metadata(work.metadata);val parent=m.optString("workUrl")
        val related=m.optJSONArray("related")?:return null
        val volumes=(0 until related.length()).mapNotNull(related::optJSONObject).filter{r->
            r.optString("relation")=="hasPart"&&r.optString("sourceWorkUrl")==parent&&
                r.optJSONArray("types")?.let{a->(0 until a.length()).any{a.optString(it) in setOf("Book","PublicationVolume")}}==true&&
                r.optString("position",r.optString("volumeNumber")).toBigDecimalOrNull()!=null
        }
        if(volumes.isEmpty())return null
        require(!m.optBoolean("publisherAttachmentGraphIncomplete")){"Publisher volume roster has unresolved attachment references"}
        val count=m.optInt("expectedTotal",-1)
        require(count==volumes.size||m.optBoolean("declaredRosterComplete")){"Publisher has not established the complete volume roster"}
        require(volumes.map{it.optString("url")}.distinct().size==volumes.size)
        val order=volumes.sortedBy{it.optString("position",it.optString("volumeNumber")).toBigDecimal()}
        require(order.map{it.optString("position",it.optString("volumeNumber")).toBigDecimal().stripTrailingZeros()}.distinct().size==order.size)
        if(selectedVolume!=null)require(order.any{AdaptiveProviderUrl.sameSelection(it.optString("url"),selectedVolume)}){"Selected volume is not in this parent edition"}
        val frontier=NexusDownloadV11VolumeInventory.open(c,source,m,parent,order,stop)
        val editionFacts=listOf("language","bookEdition","translationEdition","translator")
        val expected=editionFacts.associateWith{m.optString(it).trim()}
        val observed=editionFacts.associateWith{linkedSetOf<String>()}
        fun value(key:String,v:String)=if(key=="language")v.trim().lowercase(Locale.ROOT).let{
            when(it){"english","eng"->"en";else->it}
        }else v.trim()
        val members=order.mapIndexed{i,declared->
            active(stop)
            val url=declared.getString("url")
            val samePublisher=AdaptiveProviderUrl.samePublisher(source.url,url)
            require(GalleryListing.retainable(url)){"Volume is not a stable publisher address"}
            // Source-specific session and extraction rules must not be sent
            // to an unrelated host. This transient identity is not a new
            // website registration nor another acquisition objective.
            val volumeSource=if(samePublisher)source else Source(key("book-volume-origin\u0000"+url),url,
                declared.optString("title",work.title),"Books")
            val exact=frontier?.read(volumeSource,declared)?:NexusDownloadV11Web.discover(c,volumeSource,Scope.OBJECTIVE,null,url,stop).works.singleOrNull{
                AdaptiveProviderUrl.sameSelection(metadata(it.metadata).optString("workUrl"),url)&&it.completeInventory
            }?:error("Required volume inventory remains incomplete")
            val facts=metadata(exact.metadata)
            val sameParentPublisher=AdaptiveProviderUrl.samePublisher(parent,url)
            require(sameParentPublisher||crossSourceVolumeMatches(m,declared,facts)){"Cross-publisher volume lacks exact shared edition and translation proof"}
            for(field in editionFacts){
                val listed=value(field,declared.optString(field));val actual=value(field,facts.optString(field))
                require(listed.isBlank()||actual.isBlank()||listed==actual){"Volume source conflicts on $field"}
                val effective=actual.ifBlank{listed}
                val wanted=value(field,expected.getValue(field))
                require(wanted.isBlank()||effective==wanted){"Volume lacks the matching title $field"}
                observed.getValue(field).add(effective)
                require(observed.getValue(field).filter(String::isNotBlank).distinct().size<=1){"Incompatible volume $field"}
            }
            val member=exact.members.singleOrNull{ext(it.name) in setOf("epub","zip","cbz")}
                ?:error("Required volume is not a single complete supported book original")
            frontier?.write(volumeSource,declared,exact)
            val attested=NexusDownloadV11BookLanguage.singleVolumeEvidence(exact,member)
            attested.copy(metadata=metadata(attested.metadata)
                .put("volumeOrdinal",i+1).put("originalVolumeLabel",declared.optString("volumeNumber",declared.optString("position")))
                .put("volumeSource",url).put("volumeIdentity",exact.identity).put("volumeEdition",exact.edition)
                .apply{if(!samePublisher)put("crossSourceBookVolume",JSONObject().put("sourceId",volumeSource.id).put("url",url)
                    .put("declared",JSONObject(declared.toString())).put("actual",JSONObject(facts.toString())))}.toString())
        }
        val written=members.all{ext(it.name)=="epub"}
        require(written||members.all{ext(it.name) in setOf("zip","cbz")}){"Mixed written/illustrated editions cannot be spliced"}
        val mode=if(written)"written" else "illustrated"
        // Preserve only unanimous explicitly supplied edition metadata;
        // unknown language never becomes an inferred English edition.
        for(field in editionFacts){
            val unique=observed.getValue(field).singleOrNull()
            if(!unique.isNullOrBlank()&&expected.getValue(field).isBlank())m.put(field,unique)
            require(observed.getValue(field).size<=1){"Mixed unknown and declared volume $field"}
        }
        val stable=stableBookTitle(work.copy(metadata=m.toString()),source,parent,mode)
        val roster=members.map{member->
            val details=metadata(member.metadata)
            val stableMember=id(stable,canonicalTitleAddress(details.getString("volumeSource")))
            val name="volume-"+stableMember.take(24)+"."+ext(member.name)
            NexusDownloadV11BookLanguage.rekey(member,stableMember).copy(name=name,relativePath=name)
        }
        frontier?.finish()
        return completeBookRoster(stable.copy(completeInventory=true,members=roster,kind=mode,
            metadata=metadata(stable.metadata).put("bookFormat",mode)
                .put("destinationCategory",if(written)"books" else "comics")
                .put("inventorySource","typed-complete-publisher-volume-roster").toString()))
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
            val occurrences=mutableMapOf<String,Int>()
            for((pageOrdinal,url) in pages.withIndex()){
                val occurrence=(occurrences[url]?:0)+1;occurrences[url]=occurrence
                val stablePage=id(work,canonicalTitleAddress(chapter.url)+"\n"+url+"\n"+occurrence)
                val suffix=ext(url).takeIf{it in imageExtensions}
                val memberName="page-"+stablePage.take(24)+(suffix?.let{".$it"}?:"")
                result+=Member(stablePage,url,memberName,
                    mime=suffix?.let{"image/"+if(it=="jpg")"jpeg" else it}?:"application/octet-stream",method="direct",
                    metadata=JSONObject().put("role","book-page").put("chapterOrdinal",chapterOrdinal)
                        .put("volumeOrdinal",volume).put("chapterTitle",chapter.title).put("pageOrdinal",pageOrdinal+1)
                        .put("chapterUrl",chapter.url).put("referer",chapter.url).apply{
                            Regex("(?i)\\b(?:chapter|chapitre|ch[.]?)\\s*[-_:#.]?\\s*([0-9]+(?:[._][0-9]+)?)")
                                .find(chapter.title)?.groupValues?.get(1)?.replace('_','.')?.let{put("number",it)}
                            Regex("(?i)\\b(?:volume|vol[.]?)\\s*[-_:#.]?\\s*([0-9]+(?:[._][0-9]+)?)")
                                .find(chapter.title)?.groupValues?.get(1)?.replace('_','.')?.let{put("originalVolumeLabel",it)}
                        }.toString())
            }
        }
        require(result.isNotEmpty()&&result.map{it.id}.distinct().size==result.size)
        return result
    }

    /** The donor's authorized index and chapter parsers are reused without its
     * independent worker. A partial/free-running index is never called complete. */
    private fun novel(c:Context,source:Source,work:Work,address:String,language:String,stop:()->Boolean):List<Member>{
        require(NovelEpubParser.supportedSeries(address)){"No qualified written-series parser for this entry"}
        val languageTag=NexusDownloadV11BookLanguage.language(language)?:language.trim()
            .takeIf{it.matches(Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*"))}?:"und"
        val binding=key("legacy-novel-index-v1\n"+source.id+"\n"+source.metadata+"\n"+work.id+"\n"+work.edition+"\n"+address)
        return NexusPublicationLock.withObjectLock(c.filesDir,"v11-written-index",binding,{stop()}){
            val seen=linkedSetOf<String>()
            fun subjects(document:org.jsoup.nodes.Document)=NexusDownloadV11Web.subjects(document).filter{row->
                val kinds=row.opt("@type").let{value->when(value){
                    is String->listOf(value)
                    is JSONArray->(0 until value.length()).map{value.optString(it)}
                    else->emptyList()
                }}
                kinds.any{it.substringAfterLast('/').substringAfterLast('#') in setOf("Book","Novel","Manuscript")}
            }
            fun observe(selected:String):Triple<org.jsoup.nodes.Document,NexusDownloadV11AdaptiveBook.Window,com.azrael.galleryflow.AdaptiveProviderEngine.Continuation>{
                active(stop)
                val document=NovelEpubService.indexPage(c,selected,address,stop)
                require(NovelEpubParser.sameReaderPage(selected,document.location()))
                val coverage=NovelEpubParser.indexCoverage(document,address)
                val structured=subjects(document).flatMap{row->
                    val url=row.optString("url").ifBlank{row.optString("@id")}
                    if(url.isBlank()||!AdaptiveProviderUrl.resolve(document.location(),url).let{
                        it!=null&&(NovelEpubParser.sameReaderPage(address,it)||NovelEpubParser.sameReaderPage(document.location(),it))
                    })emptyList() else listOf("numberOfChapters","chapterCount","totalChapters").mapNotNull{row.optString(it).toLongOrNull()}
                }
                val counts=(listOfNotNull(coverage.expected)+structured).distinct()
                require(counts.size<=1&&counts.all{it>0}){"Conflicting publisher chapter totals"}
                val chapters=NovelEpubParser.chapters(document,address)
                require(chapters.isNotEmpty())
                val revisions=mutableMapOf<String,Pair<String,String>>()
                val keys=chapters.map{checkNotNull(NovelEpubParser.pageIdentity(it.url))}.toSet()
                for(anchor in document.select("a[href]")){
                    val href=NovelEpubParser.pageIdentity(anchor.absUrl("href"))?:continue
                    if(href !in keys)continue
                    val version=anchor.attr("data-revision").takeIf(String::isNotBlank)
                    val modified=listOf("data-updated","data-last-modified").firstNotNullOfOrNull{a->
                        anchor.attr(a).takeIf{it.isNotBlank()}
                    }?:anchor.selectFirst("time[datetime]")?.attr("datetime")?.takeIf{it.isNotBlank()}
                    val revision=version?.let{it to "version"}?:modified?.let{it to "modified"}
                    if(revision!=null){
                        val previous=revisions[href]
                        require(previous==null||previous.second!=revision.second||previous.first==revision.first){"Conflicting exact chapter revision"}
                        if(previous==null||previous.second!="version"&&revision.second=="version")revisions[href]=revision
                    }
                }
                val window=NexusDownloadV11AdaptiveBook.Window(chapters.map{chapter->
                    val revision=revisions[NovelEpubParser.pageIdentity(chapter.url)]
                    NexusDownloadV11AdaptiveBook.Chapter(chapter.url,chapter.number,chapter.title,revision?.first,revision?.second)
                },counts.singleOrNull(),coverage.declaredFull,null)
                return Triple(document,window,NovelEpubParser.indexContinuation(document,address,seen))
            }
            // The live first page is always required. Retained later pages
            // are eligible only under an independently declared title revision.
            val first=observe(address)
            require(NexusDownloadV11AdaptiveBook.firstPage(first.first,first.first.location())){
                "Selected novel index exposes an earlier publisher page"
            }
            val authority=NexusDownloadV11WorkPages.root(first.first,subjects(first.first))
            val frontier=authority?.let{NexusDownloadV11ChapterCensus.open(c,binding,address,it,first.second,first.third,stop,
                NovelEpubParser::indexAddress,NovelEpubParser::chapterAddress,NovelEpubParser::sameReaderPage)}
            val chapters=linkedMapOf<String,NexusDownloadV11AdaptiveBook.Chapter>()
            var current:String?=address;var expected:Long?=null
            var terminal=false;var freshRequired=false;var usedRetained=false
            while(current!=null){
                active(stop);val selected=current
                require(seen.none{NovelEpubParser.sameReaderPage(it,selected)}&&seen.add(selected)){"Repeated novel index"}
                val retained=if(selected==address||freshRequired)null else frontier?.read(selected)
                if(retained!=null)usedRetained=true
                val actual=if(selected==address)first else if(retained==null)observe(selected)else null
                val incoming=actual?.second?:checkNotNull(retained).window
                val continuation=actual?.third?:checkNotNull(retained).continuation
                if(actual!=null&&selected!=address){
                    if(authority==null||!NexusDownloadV11WorkPages.witness(actual.first,address,authority,subjects(actual.first))){
                        freshRequired=true;frontier?.invalidate()
                        require(!usedRetained){"Cannot extend retained title census with unversioned page; retry from title"}
                    }else if(!freshRequired)frontier?.write(selected,incoming,continuation)
                }
                if(incoming.expected!=null&&expected!=null&&incoming.expected!=expected){
                    frontier?.invalidate();error("Publisher chapter total changed during enumeration")
                }
                expected=expected?:incoming.expected
                val count=chapters.size
                for(chapter in incoming.chapters){
                    val exact=checkNotNull(NovelEpubParser.pageIdentity(chapter.url));val old=chapters[exact]
                    if(old!=null&&(old.number!=chapter.number||old.revision!=null&&chapter.revision!=null&&
                        old.revisionKind==chapter.revisionKind&&old.revision!=chapter.revision)){
                        frontier?.invalidate();error("Publisher chapter changed during enumeration")
                    }
                    if(old==null||old.revision==null&&chapter.revision!=null||
                        old.revisionKind!="version"&&chapter.revisionKind=="version")chapters[exact]=chapter
                }
                require(chapters.size>count&&expected?.let{chapters.size.toLong()<=it}!=false){
                    frontier?.invalidate();"Repeated or oversized novel roster"
                }
                require(!incoming.declaredFull||continuation.address==null){"Publisher full novel roster contradicts its continuation"}
                current=continuation.address;terminal=continuation.explicitEnd
                val next=current
                require(next==null||NovelEpubParser.indexAddress(address,next)&&seen.none{NovelEpubParser.sameReaderPage(it,next)}){"Invalid novel continuation"}
            }
            require(chapters.isNotEmpty()&&(expected?.let{chapters.size.toLong()==it}?: (first.second.declaredFull||
                NexusDownloadV11AdaptiveBook.positiveFirstPage(first.first)&&terminal))){
                "The complete novel index remains unavailable; no exact count or first-to-terminal publisher roster"
            }
            val ordered=chapters.values.sortedWith(compareBy<NexusDownloadV11AdaptiveBook.Chapter>{it.number}.thenBy{it.url})
            require(ordered.map{it.number}.distinct().size==ordered.size){"Conflicting chapter numbers require an exact volume/edition mapping"}
            frontier?.finish()
            ordered.mapIndexed{i,ch->
                val stableChapter=id(work,checkNotNull(NovelEpubParser.pageIdentity(ch.url)))
                Member(stableChapter,ch.url,"chapter-"+stableChapter.take(24)+".epub",
                    mime="application/epub+zip",method="novel-chapter",
                    metadata=JSONObject().put("seriesUrl",address).put("chapterOrdinal",i+1).put("language",languageTag)
                        .put("number",ch.number).put("chapterTitle",ch.title).put("role","written-chapter").apply{
                            ch.revision?.let{put("sourceRevision",it)};ch.revisionKind?.let{put("sourceRevisionKind",it)}
                        }.toString())}
        }
    }

    override fun retrieve(context:Context,source:Source,work:Work,member:Member,destination:File,stop:()->Boolean):File{
        NexusDownloadV11BookCoverage.route(source,work,member)?.let{actual->
            return retrieve(context,actual.source,actual.work,actual.member,destination,stop)
        }
        val variant=metadata(work.metadata).optJSONObject("englishSourceVariant")
        if(variant!=null)throw java.io.IOException("English source requires a current complete original chapter inventory comparison")
        val volume=metadata(member.metadata).optJSONObject("crossSourceBookVolume")
        if(volume!=null){
            require(source.module=="Books"&&member in work.members&&work.completeInventory)
            val url=volume.getString("url")
            val parent=metadata(work.metadata)
            val declaration=volume.getJSONObject("declared")
            val actual=volume.getJSONObject("actual")
            val relations=parent.optJSONArray("related")?:JSONArray()
            require(GalleryListing.retainable(url)&&!AdaptiveProviderUrl.samePublisher(source.url,url)&&
                (0 until relations.length()).any{relations.optJSONObject(it)?.toString()==declaration.toString()}&&
                declaration.optString("relation")=="hasPart"&&declaration.optString("sourceWorkUrl")==parent.optString("workUrl")&&
                AdaptiveProviderUrl.sameSelection(url,declaration.optString("url"))&&
                (AdaptiveProviderUrl.samePublisher(parent.optString("workUrl"),url)||crossSourceVolumeMatches(parent,declaration,actual))&&
                AdaptiveProviderUrl.sameSelection(url,actual.optString("workUrl")))
            return NexusDownloadV11Web.retrieve(context,Source(volume.getString("sourceId"),url,work.title,"Books"),work,member,destination,stop)
        }
        if(member.method=="exact-package-dependency")return retrieveDependency(context,source,work,member,destination,stop)
        if(member.method !in setOf("novel-text","novel-chapter"))return NexusDownloadV11Web.retrieve(context,source,work,member,destination,stop)
        require(source.module=="Books")
        val m=metadata(member.metadata);val address=m.getString("seriesUrl")
        if(member.method=="novel-chapter"&&m.optString("chapterReader")=="adaptive-v1"){
            val page=NexusDownloadV11AdaptiveBook.reader(context,source,work,member,destination,stop)
            return NexusDownloadV11WrittenChapter.materialize(context,source,work,member,page,
                m.getString("chapterTitle"),m.getString("language"),destination,stop)
        }
        require(NovelEpubParser.chapterAddress(address,member.url))
        val reader=NovelChapterTransport(context,address,stop)
        val listed=NovelChapter(m.getDouble("number"),m.getString("chapterTitle"),member.url)
        val page=reader.load(member.url)
        val actual=NovelEpubParser.readerChapter(page,member.url,listed)
        require(actual.number==listed.number)
        if(member.method=="novel-chapter"){
            require(work.completeInventory&&member in work.members)
            val ordinal=m.getInt("chapterOrdinal")
            require(work.members.getOrNull(ordinal-1)?.id==member.id)
            val neighbors=listOfNotNull(work.members.getOrNull(ordinal-2),work.members.getOrNull(ordinal)).filter{
                metadata(it.metadata).optInt("chapterOrdinal") in setOf(ordinal-1,ordinal+1)
            }.map(Member::url)
            fun continuation(doc:org.jsoup.nodes.Document)=NexusDownloadV11AdaptiveBook.withinChapterContinuation(doc,
                source.copy(url=doc.location()),neighbors,NovelEpubParser::sameReaderPage)
            // The already completed native request supplies the real first
            // page. Only explicit, independently bound within-chapter next
            // pages are loaded through the existing same-series transport.
            // No second fetch of the first page or guessed chapter endpoint.
            val complete=NexusDownloadV11ChapterPages.assemble(context,source,work,member,destination,page,listed.number,
                neighbors,::continuation,stop,pageLoader=reader::load,samePage=NovelEpubParser::sameReaderPage)
            return NexusDownloadV11WrittenChapter.materialize(context,source,work,member,complete,
                listed.title,m.getString("language"),destination,stop)
        }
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

    internal fun audioBook(raw:String)=raw.lowercase(Locale.ROOT).replace(Regex("[^a-z]"),"") in setOf("audiobook","audiobooks","spokenbook","spokenbooks")
    private fun excludedAudioWork(source:Source,work:Work):Boolean{
        val group=metadata(work.metadata)
        if(audioBook(group.optString("audioKind",metadata(source.metadata).optString("audioKind"))))return true
        val audio=work.members.filter(::supportedAudio)
        return audio.isNotEmpty()&&audio.all{audioBook(metadata(it.metadata).optString("audioKind"))}
    }
    internal fun recordings(source:Source,work:Work):List<Work>{
        val album=metadata(work.metadata)
        val tracks=work.members.filter(::supportedAudio)
        if(audioBook(album.optString("audioKind",metadata(source.metadata).optString("audioKind"))))return emptyList()
        if(tracks.isEmpty())return listOf(work.copy(completeInventory=false))
        return tracks.filterNot{audioBook(metadata(it.metadata).optString("audioKind"))}.map{track->
            val info=metadata(track.metadata)
            val memberKey=info.optString("memberKey").takeIf{it.isNotBlank()}?:track.url
            val memberRecording=info.optString("recordingId").takeIf{it.isNotBlank()}
            val workRecording=album.optString("recordingId").takeIf{it.isNotBlank()&&tracks.size==1&&album.optString("audioCreditScope")!="release"}
            val recording=memberRecording?:workRecording?:track.sha256?.let{"sha256:"+it}?:work.identity+"|"+memberKey
            val recordingEvidence=when{
                memberRecording!=null->info.optString("recordingIdentityEvidence").ifBlank{"retained-member-identity"}
                workRecording!=null->album.optString("recordingIdentityEvidence").ifBlank{"retained-work-identity"}
                track.sha256!=null->"exact-source-digest"
                else->"source-member"
            }
            val edition=info.optString("edition").takeIf{it.isNotBlank()}
                ?:key(track.sha256?:info.optString("sourceRevision").takeIf{it.isNotBlank()}?:track.url)
            val m=JSONObject(album.toString()).put("destinationCategory","audio").put("recordingId",recording)
                .put("releaseId",album.optString("releaseId",work.identity))
                .put("albumTitle",album.optString("albumTitle",work.title))
                .put("albumCompletionRequired",false)
                .put("recordingIdentityEvidence",recordingEvidence)
            val memberScope=info.optString("audioCreditScope")
            val sameSingleRecording=tracks.size==1&&album.optString("audioCreditScope")=="recording"&&
                workRecording!=null&&(memberRecording==null||memberRecording==workRecording)
            // Retain a parent recording scope only for its same exact single
            // recording. A release or ambiguous parent is not track evidence.
            if(!sameSingleRecording){
                m.remove("credits")
                if(m.optString("audioCreditScope")=="recording")m.remove("audioCreditScope")
            }
            // Individual supplied credits/recording variants take precedence;
            // filename and album membership alone do not identify a recording.
            for(field in listOf("artist","artists","credits","trackNumber","releaseDate","associatedWork","recordingVariant","audioKind","coverUrl"))
                if(info.has(field))m.put(field,info.get(field))
            if(memberScope=="recording"&&memberRecording!=null){
                // This was an explicit actual track witness, not a scope
                // invented because its metadata happened to have a name.
                m.put("audioCreditScope","recording")
            }else if(memberScope=="release"){
                m.put("audioCreditScope","release")
                if(info.has("credits"))m.put("releaseCredits",info.get("credits"))
                m.remove("credits")
            }else if(info.has("credits")){
                // A legacy credit list without declared recording scope
                // remains inspectable but cannot qualify autonomous K05.
                m.remove("audioCreditScope")
            }
            if(!m.has("artist"))album.optString("creator").takeIf{it.isNotBlank()}?.let{m.put("artist",it)}
            val kind=m.optString("audioKind",work.kind)
            if(kind.lowercase() in setOf("music","song","soundtrack","recording"))m.put("audioFormat","music")
            else if(kind.lowercase() in setOf("sound","voice","asmr","audio-drama","speech","sound-effect"))m.put("audioFormat","sound")
            val title=info.optString("title",if(tracks.size==1)work.title else track.name.substringBeforeLast('.'))
            val recordingMember=key(source.id+"\u0000"+recording+"\u0000"+edition+"\u0000recording")
            val recordingName=clean(title)+"-"+recordingMember.take(10)+"."+ext(track.name)
            val exactTrack=track.copy(id=recordingMember,name=recordingName,relativePath=recordingName)
            // An album's completeness is not an acquisition requirement.
            // A positively identified individual recording with an explicit
            // original extent can proceed while the album catalogue grows.
            val completeRecording=memberRecording!=null&&info.optString("recordingIdentityEvidence")=="publisher-declared"&&
                info.optString("audioCreditScope")=="recording"&&track.method in setOf("direct","web-refresh")&&
                (track.bytes?.let{it>0L}==true||track.sha256!=null)&&
                tracks.count{metadata(it.metadata).optString("recordingId")==memberRecording}==1
            work.copy(id=key(source.id+"\u0000"+recording+"\u0000"+edition),title=title,
                identity=recording,edition=edition,members=listOf(exactTrack),completeInventory=work.completeInventory||completeRecording,
                kind=m.optString("audioKind",work.kind),metadata=m.toString(),
                explicit=work.explicit&&(tracks.size==1||album.optString("selectedMemberId")==track.id))
        }
    }

    /** An explicit external dependency is an original member of the
     * selected package, not a second acquisition objective or subscription.
     * Its exact publisher page, stable original URL, version, path and SHA
     * are required. No same-name resource inference or executable loading. */
    private fun externalDependency(source:Source,work:Work,dep:JSONObject,sha:String):Member?{
        if(source.module !in setOf("Games","3D Assets"))return null
        val referer=metadata(work.metadata).optString("workUrl")
        if(!GalleryListing.retainable(referer)||!AdaptiveProviderUrl.sameProvider(source.url,referer))return null
        val locator=AdaptiveProviderUrl.resolve(referer,dep.optString("url",dep.optString("contentUrl")))
            ?.takeIf(GalleryListing::retainable)?:return null
        val identity=dep.optString("resourceIdentity",dep.optString("identifier",dep.optString("memberId"))).takeIf{it.isNotBlank()}?:return null
        val version=dep.optString("version").takeIf{it.isNotBlank()}?:return null
        val relative=runCatching{path(dep.optString("relativePath",dep.optString("path")))}.getOrNull()?:return null
        val bytes=dep.optLong("bytes",dep.optLong("contentSize",-1L)).takeIf{it>0}
        val declared=dep.optString("mime",dep.optString("encodingFormat")).substringBefore(';').trim().lowercase(Locale.ROOT)
        val format=AdaptiveFileFormat.fromName(relative)
        val mime=declared.ifBlank{format?.mime?:when(ext(relative)){
            "png"->"image/png";"jpg","jpeg"->"image/jpeg";"webp"->"image/webp";"zip"->"application/zip"
            else->"application/octet-stream"
        }}
        if(!mime.matches(Regex("[a-z0-9][a-z0-9.+-]*/[a-z0-9][a-z0-9.+-]*"))||
            mime=="text/html"||format!=null&&declared.isNotBlank()&&declared!="application/octet-stream"&&AdaptiveFileFormat.fromMime(declared)!=format)return null
        val data=JSONObject().put("memberKey",dep.optString("memberId",dep.optString("identifier",identity)))
            .put("resourceIdentity",identity).put("version",version).put("requiredRelativePath",dep.optBoolean("requiredRelativePath",true))
            .put("publisherRelativePath",relative).put("externalDependency",true).put("referer",referer)
            .put("sourcePage",referer).put("sourceDependency",JSONObject(dep.toString()))
        // Preserve the actual declaration even when malformed. The common
        // resource reuse gate cannot treat an invalid assertion as an
        // absent compatibility scope; ordinary exact retrieval stays usable.
        if(dep.has("compatibility"))data.put("compatibility",dep.get("compatibility"))
        return Member(key(work.id+"\u0000dependency\u0000"+identity+"\u0000"+version+"\u0000"+relative+"\u0000"+sha),
            locator,relative.substringAfterLast('/'),mime,bytes,sha,"exact-package-dependency",data.toString(),relative)
    }

    internal fun exactDependency(source:Source,work:Work,member:Member):Boolean{
        val info=metadata(member.metadata);val sha=member.sha256?:return false
        val declaration=info.optJSONObject("sourceDependency")?:return false
        return work.completeInventory&&member in work.members&&externalDependency(source,work,declaration,sha)==member
    }

    private fun retrieveDependency(context:Context,source:Source,work:Work,member:Member,destination:File,stop:()->Boolean):File{
        require(exactDependency(source,work,member))
        return NexusDownloadV11Web.retrieve(context,source,work,member,destination,stop)
    }

    private val updateRoles=setOf("update","patch","dlc","expansion","translation-patch")
    internal fun gameUpdate(work:Work):Boolean=metadata(work.metadata).optString("releaseRole").lowercase(Locale.ROOT) in updateRoles

    /** Exact source-declared dependency slots, never an approximate filename.
     * A base dependency is deliberately not copied into a patch package. */
    internal fun packageInventory(source:Source,work:Work):Work{
        val m=metadata(work.metadata)
        val site=metadata(source.metadata)
        val compat=m.optJSONObject("compatibility")?:site.optJSONObject("compatibility")
        if(compat!=null)m.put("compatibility",compat)
        if(source.module=="Games"){
            m.put("destinationCategory","games").put("requiresExplicitSelection",true).put("installationVerified",false)
            if(!m.has("platform"))m.optString("gamePlatform").takeIf{it.isNotBlank()}?.let{m.put("platform",it)}
        }else m.put("destinationCategory","assets").put("renderingVerified",false)
        val dependencies=m.optJSONArray("dependencies")?:JSONArray()
        val resolved=JSONArray()
        var valid=true
        val members=work.members.toMutableList()
        for(i in 0 until dependencies.length()){
            val dep=dependencies.optJSONObject(i)
            val sha=dep?.optString("sha256")?.lowercase(Locale.ROOT)
            if(dep==null||sha==null||!sha.matches(Regex("[0-9a-f]{64}"))){valid=false;continue}
            val baseKey=dep.optString("baseMemberId")
            val localKey=dep.optString("memberId",dep.optString("identifier"))
            if(baseKey.isNotBlank()&&source.module=="Games"&&gameUpdate(work)){
                resolved.put(JSONObject(dep.toString()).put("sha256",sha).put("scope","base"))
                continue
            }
            val candidates=members.filter{member->
                localKey.isNotBlank()&&(member.id==localKey||metadata(member.metadata).optString("memberKey")==localKey)&&
                    member.sha256?.equals(sha,true)==true&&
                    (!dep.has("version")||metadata(member.metadata).optString("version")==dep.optString("version"))
            }
            val external=if(candidates.isEmpty())externalDependency(source,work,dep,sha)else null
            val selected=candidates.singleOrNull()?:external
            if(selected==null){valid=false;continue}
            if(external!=null){
                // Duplicate slots with divergent original bytes cannot
                // become a package whose required paths silently conflict.
                if(members.any{it.relativePath.equals(external.relativePath,true)||it.id==external.id}){valid=false;continue}
                members.add(external)
            }
            resolved.put(JSONObject(dep.toString()).put("memberId",selected.id).put("sha256",sha).put("scope","package")
                .put("requiredRelativePath",metadata(selected.metadata).optBoolean("requiredRelativePath",true)))
        }
        m.put("resolvedDependencies",resolved).put("dependencyDeclarationsResolved",valid)
        if(source.module=="Games"){
            val base=m.optJSONObject("compatibleBase")
            val isUpdate=gameUpdate(work)
            val compatible=isUpdate&&base!=null&&base.optString("identity").isNotBlank()&&base.optString("edition").isNotBlank()&&
                base.optString("platform").isNotBlank()&&platformKey(base.optString("platform"))==platformKey(m.optString("platform"))&&
                valid&&(0 until resolved.length()).any{resolved.getJSONObject(it).optString("scope")=="base"}
            m.put("compatibleUpdate",compatible)
            if(compatible){
                val actual=checkNotNull(base)
                m.put("baseEdition",actual.getString("edition")).put("baseIdentity",actual.getString("identity"))
                actual.optString("title").takeIf{it.isNotBlank()}?.let{m.put("gameTitle",it)}
            }
        }
        // Keep the release's own identity. A distinct update must never
        // impersonate its base or a standalone game with a similar name.
        val invalidLayout=members.any{member->
            val info=metadata(member.metadata)
            info.optBoolean("publisherRelativePathInvalid")||
                runCatching{path(member.relativePath)}.isFailure
        }||members.map{it.relativePath.lowercase(Locale.ROOT)}.distinct().size!=members.size
        return work.copy(members=members,metadata=m.toString(),completeInventory=work.completeInventory&&!invalidLayout&&valid&&(!gameUpdate(work)||m.optBoolean("compatibleUpdate")))
    }

    /** A selected game is maintained only from its exact owned base edition
     * and platform, and independently verified original dependency hashes. */
    private fun platformKey(raw:String)=raw.trim().lowercase(Locale.ROOT)
    private fun releaseVersion(row:JSONObject)=row.optString("releaseVersion").ifBlank{
        row.optString("gameVersion").ifBlank{row.optString("version")}}
    private fun globalGameIdentity(raw:String):String?{
        val uri=runCatching{java.net.URI(raw.trim()).normalize()}.getOrNull()?:return null
        // A provider-local number or unscoped title is not a cross-provider ID.
        if(uri.scheme?.lowercase(Locale.ROOT)!="https"||uri.host.isNullOrBlank()||
            uri.userInfo!=null||uri.rawQuery!=null||uri.fragment!=null||uri.rawPath.isNullOrBlank()||uri.rawPath=="/")return null
        return "https://"+uri.host.lowercase(Locale.ROOT)+
            (if(uri.port in setOf(-1,443))"" else ":${uri.port}")+uri.rawPath.trimEnd('/')
    }
    internal fun matchesOwnedBase(update:Work,base:Work,verified:Map<String,String>):Boolean{
        val u=metadata(update.metadata);val b=metadata(base.metadata)
        if(!u.optBoolean("compatibleUpdate")||base.module!="Games"||!base.completeInventory||gameUpdate(base)||
            base.edition!=u.optString("baseEdition")||platformKey(b.optString("platform"))!=platformKey(u.optString("platform"))||
            u.optString("platform").isBlank()||base.members.isEmpty())return false
        val identity=u.optString("baseIdentity")
        val identities=listOf(base.identity,b.optString("publisherIdentity"),b.optString("workUrl"))
        val crossSource=update.sourceId!=base.sourceId
        if(identity.isBlank())return false
        if(crossSource){
            val global=globalGameIdentity(identity)?:return false
            if(identities.none{globalGameIdentity(it)==global})return false
            val requiredVersion=u.optJSONObject("compatibleBase")?.let(::releaseVersion).orEmpty()
            if(requiredVersion.isBlank()||releaseVersion(b)!=requiredVersion)return false
        }else if(identity !in identities)return false
        // Same-source declarations that specify a base version are checked too.
        val expectedVersion=u.optJSONObject("compatibleBase")?.let(::releaseVersion).orEmpty()
        if(expectedVersion.isNotBlank()&&releaseVersion(b)!=expectedVersion)return false
        if(base.members.any{verified[it.id]?.matches(Regex("[0-9a-fA-F]{64}"))!=true})return false
        val deps=u.optJSONArray("resolvedDependencies")?:return false
        val baseDeps=(0 until deps.length()).map(deps::getJSONObject).filter{it.optString("scope")=="base"}
        return baseDeps.isNotEmpty()&&baseDeps.all{dep->
            val key=dep.optString("baseMemberId")
            val sha=dep.optString("sha256")
            val declaredPath=dep.optString("baseRelativePath")
            val named=base.members.filter{it.id==key||metadata(it.metadata).optString("memberKey")==key||
                declaredPath.isNotBlank()&&it.relativePath==declaredPath}
            // Independently verified exact original bytes are a valid cross-site
            // dependency correspondence when local member identifiers differ.
            // Ambiguous identical bytes in several slots do not prove a path.
            val matching=if(named.isNotEmpty())named else if(crossSource)base.members.filter{verified[it.id]?.equals(sha,true)==true} else emptyList()
            val member=matching.singleOrNull()
            member!=null&&verified[member.id]?.equals(sha,true)==true&&
                (declaredPath.isBlank()||member.relativePath==declaredPath)&&
                (!dep.has("version")||metadata(member.metadata).optString("version")==dep.optString("version"))
        }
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
            "Books"->assembleBook(work,files,directory,stop,emptyMap(),context=context)
            "Audio"->listOf(audio(work,files,stop))
            "Games","3D Assets"->{
                if(gameUpdate(work))require(NexusDownloadV11Store(context).use{it.verifiedGameBase(work)}){"The exact compatible base game is not verified in the Library"}
                packageOutputs(work,files,stop)
            }
            else->error("Unsupported specialist work")
        }
    }

    private fun ordered(members:List<Member>,field:String):List<Member>{
        if(members.size==1&&field=="volumeOrdinal"&&!metadata(members.single().metadata).has(field))return members
        val ordinals=members.map{metadata(it.metadata).getInt(field)}
        require(ordinals.sorted()==(1..members.size).toList()){"Incomplete or ambiguous $field inventory"}
        return members.sortedBy{metadata(it.metadata).getInt(field)}
    }

    /** Exact archived leaf from the previously verified original package.
     * The runtime must first verify the outer receipt and current member
     * binding. The assembler independently verifies the streamed leaf hash,
     * length and ZIP CRC before admitting the new package. No source file is
     * reconstructed or counted as a fresh download. */
    data class RetainedBookPage(val archive:File,val path:String,val sha256:String,val bytes:Long,
                                val sourceSha256:String=sha256,val sourceBytes:Long=bytes)
    data class RetainedEnglishChapter(val file:File,val sourceSha256:String,val sourceBytes:Long)
    internal fun retainedPage(work:Work,member:Member,archive:File,priorMemberMetadata:JSONObject):RetainedBookPage?{
        if(work.module!="Books"||!work.completeInventory||member !in work.members||
            work.members.any{!supportedImage(it)}||priorMemberMetadata.optString("kind").isNotBlank())return null
        val path=runCatching{path(priorMemberMetadata.getString("path"))}.getOrNull()?:return null
        val sha=priorMemberMetadata.optString("sha256").takeIf{it.matches(Regex("[0-9a-f]{64}"))}?:return null
        val bytes=priorMemberMetadata.optLong("bytes",-1).takeIf{it>0}?:return null
        val source=NexusDownloadV11EnglishAdmission.sourceProof(priorMemberMetadata)?:return null
        if(!archive.isFile||member.sha256?.equals(source.sha256,true)==false||member.bytes?.let{it!=source.bytes}==true)return null
        return RetainedBookPage(archive,path,sha,bytes,source.sha256,source.bytes)
    }

    internal fun assembleBook(work:Work,files:Map<String,File>,directory:File,stop:()->Boolean):List<Output> =
        assembleBook(work,files,directory,stop,emptyMap())
    internal fun assembleBook(work:Work,files:Map<String,File>,directory:File,stop:()->Boolean,
                              retainedPages:Map<String,RetainedBookPage>,assemblyIdentity:String?=null,context:Context?=null):List<Output>{
        NexusDownloadV11BookCoverage.requireCompleteComparison(work)
        require(files.keys.intersect(retainedPages.keys).isEmpty()&&files.keys+retainedPages.keys==work.members.map{it.id}.toSet())
        require(retainedPages.isEmpty()||work.members.all(::supportedImage))
        val m=metadata(work.metadata)
        val members=work.members
        val extensions=members.map{ext(it.name)}.toSet()
        val written=m.optString("bookFormat")=="written"||extensions==setOf("epub")
        val filename=clean(work.title)+(if(written)".epub" else ".zip")
        val facts=JSONObject(m.toString()).put("completePackage",true)
            .put("destinationCategory",if(written)"books" else "comics")
        val archiveCoverage=m.optJSONObject("originalChapterCoverage")
        if(archiveCoverage?.optBoolean("archiveComparisonRequired")==true){
            require(retainedPages.isEmpty()&&context!=null)
            val declared=archiveCoverage.optJSONArray("archiveVolumes")?:JSONArray().put(JSONObject()
                .put("volumeOrdinal",1).put("originalVolumeLabel","single")
                .put("originalArchiveMember",archiveCoverage.getString("originalArchiveMember"))
                .put("englishArchiveMember",archiveCoverage.getString("englishArchiveMember")))
            require(declared.length()>0)
            val consumed=linkedSetOf<String>();val selected=mutableListOf<Pair<String,File>>();val comparison=JSONArray()
            for(i in 0 until declared.length()){
                active(stop);val volume=declared.getJSONObject(i)
                require(volume.getInt("volumeOrdinal")==i+1)
                val original=volume.getString("originalArchiveMember")
                val english=volume.optString("englishArchiveMember").takeIf{it.isNotBlank()&&it!="null"}
                require(consumed.add(original)&&english?.let(consumed::add)!=false)
                val originalFile=files.getValue(original);verifyArchive(originalFile,stop,written)
                val chosen=if(english!=null){
                    val englishFile=files.getValue(english);verifyArchive(englishFile,stop,written)
                    NexusDownloadV11ArchiveVolumePreparation.select(context,originalFile,englishFile,written,directory,
                        key(work.id+"\n"+work.edition+"\n"+original),stop,work.title)
                }else NexusDownloadV11ArchiveChapters.Selection(originalFile,JSONObject()
                    .put("schema","nexus.archive-chapter-comparison/1")
                    .put("selection","original-only-translation").put("reason","no-comparable-english-volume")
                    .put("chapterCorrespondenceEstablished",false))
                verifyArchive(chosen.file,stop,written)
                val label=volume.getString("originalVolumeLabel")
                selected+=label to chosen.file
                comparison.put(JSONObject().put("volumeOrdinal",i+1).put("originalVolumeLabel",label)
                    .put("originalArchiveMember",original).put("englishArchiveMember",english?:JSONObject.NULL)
                    .put("chapterComparison",chosen.proof))
                if(declared.length()==1&&(chosen.file==originalFile||english!=null&&chosen.file==files.getValue(english)))
                    facts.put("archiveMembers",JSONObject().put(if(chosen.file==originalFile)original else checkNotNull(english),
                        JSONObject().put("kind","whole-archive-v1")))
            }
            require(consumed==files.keys)
            facts.put("actualArchiveChapterComparison",JSONObject().put("schema","nexus.multi-volume-archive-comparison/1")
                .put("completeOriginalVolumeRoster",true).put("volumeCount",selected.size).put("volumes",comparison))
            if(selected.size==1&&(written||exactIllustratedLayout(selected.single().second,stop)))return listOf(Output(selected.single().second,filename,
                if(written)"application/epub+zip" else "application/zip","Books",members.map{it.id},metadata=facts.toString()))
            val identity=assemblyIdentity?:key(work.id+"\n"+work.edition)
            val output=File(directory,"ordered-physical-book-"+identity+(if(written)".epub"else ".zip"))
            val partial=File(directory,"ordered-physical-book-"+identity+".part")
            require(output.canonicalFile.parentFile==directory.canonicalFile&&partial.canonicalFile.parentFile==directory.canonicalFile)
            try{
                // The generic reader joiner flattens comic pages. Download
                // instead keeps every ordered original volume and chapter.
                if(!written){
                    facts.remove("archiveMembers") // normalized bytes are not a whole-source archive
                    ZipOutputStream(partial.outputStream().buffered()).use{out->
                        out.setLevel(0)
                        selected.forEachIndexed{v,(_,file)->
                            appendIllustratedVolume(out,file,if(selected.size>1)number(v+1)+"/"else "",stop)
                        }
                    }
                }else NexusBookJoiner(partial,work.title,true,stop,{NexusPhoneBudget.spendable(directory)},java.time.Instant.parse("1980-01-01T00:00:00Z")).use{join->
                    for((label,file) in selected){
                        active(stop)
                        val labels=if(written)com.openlocal.office.core.BookArchive(context,android.net.Uri.fromFile(file),true).use{reader->
                            linkedMapOf<String,String>().apply{
                                for(i in 0 until reader.chapterCount()){
                                    active(stop);require(put(checkNotNull(reader.chapterMember(i)),reader.chapterTitle(i))==null)
                                }
                            }
                        }else null
                        join.add(file,"Volume "+label,labels)
                    }
                    join.finish()
                }
                verifyArchive(partial,stop,written);active(stop)
                if(output.exists())require(output.delete());require(partial.renameTo(output))
                return listOf(Output(output,filename,if(written)"application/epub+zip"else "application/zip",
                    "Books",members.map{it.id},metadata=facts.toString()))
            }finally{partial.delete()}
        }
        // A verified, explicitly selected single written text input goes
        // to the B04 converter in private staging. It is not published as
        // a TXT book, nor accepted as an EPUB based on its file extension.
        if(extensions==setOf("txt")){
            require(written&&members.size==1)
            val member=members.single();val file=files.getValue(member.id)
            require(member.mime=="text/plain")
            NexusDownloadV11WrittenText.verify(file,stop)
            facts.put("archiveMembers",JSONObject().put(member.id,JSONObject().put("kind","whole-archive-v1")))
            return listOf(Output(file,clean(work.title)+".txt","text/plain","Books",listOf(member.id),
                metadata=facts.put("destinationCategory","books").toString()))
        }
        // A selected standalone prose package is only a private source.
        // B04 will independently verify its complete actual reading and
        // construct the sole retained English EPUB before publication.
        if(extensions.all{it in NexusDownloadV11WrittenProse.extensions}){
            require(m.optString("bookFormat")=="written"&&members.size==1&&work.completeInventory)
            val member=members.single();val file=files.getValue(member.id)
            require(NexusDownloadV11WrittenProse.matches(member.name,member.mime))
            NexusDownloadV11WrittenProse.verify(file,member.mime,stop)
            val suffix=checkNotNull(NexusDownloadV11WrittenProse.extension(member.mime))
            facts.put("archiveMembers",JSONObject().put(member.id,JSONObject().put("kind","whole-archive-v1")))
            return listOf(Output(file,clean(work.title)+"."+suffix,member.mime,"Books",listOf(member.id),
                metadata=facts.put("destinationCategory","books").toString()))
        }
        // A genuine selected source PDF remains a private PDF until the
        // independent B04 converter has verified and certified every page.
        // A written PDF uses the verified text+page route, not a bare
        // text projection; unclassified PDF stays private and pending.
        if(extensions==setOf("pdf")){
            require(members.size==1);val member=members.single();val file=files.getValue(member.id)
            require(file.inputStream().use{String(it.readNBytes(5),Charsets.US_ASCII)}=="%PDF-")
            facts.put("archiveMembers",JSONObject().put(member.id,JSONObject().put("kind","whole-archive-v1")))
            return listOf(Output(file,clean(work.title)+".pdf","application/pdf","Books",listOf(member.id),metadata=facts.put("destinationCategory",if(m.optString("bookFormat")=="illustrated")"comics" else "books").toString()))
        }
        require(directory.isDirectory||directory.mkdirs())
        val temp=File(directory,"book-"+key(work.id+"\n"+work.edition)+".part")
        val target=File(directory,"book-"+key(work.id+"\n"+work.edition)+(if(written)".epub" else ".zip"))
        require(temp.canonicalFile.parentFile==directory.canonicalFile&&target.canonicalFile.parentFile==directory.canonicalFile)
        try{
            if(written&&extensions==setOf("epub")){
                val chapterMembers=members.all{it.method=="novel-chapter"}
                val volumes=ordered(members,if(chapterMembers)"chapterOrdinal" else "volumeOrdinal")
                if(volumes.size==1){
                    val original=files.getValue(volumes.single().id)
                    verifyArchive(original,stop,true)
                    facts.put("archiveMembers",JSONObject().put(volumes.single().id,JSONObject().put("kind","whole-archive-v1")))
                    return listOf(Output(original,filename,"application/epub+zip","Books",members.map{it.id},metadata=facts.toString()))
                }
                // Record the real first construction time for this exact
                // input byte roster. A retry regenerates the same package
                // and reopens its English certification/checkpoint instead
                // of losing progress to ZIP/OPF wall-clock timestamps.
                val modified=assemblyIdentity?.let{identity->
                    require(p.sha.matches(identity))
                    val time=android.util.AtomicFile(File(directory,"assembly-time-"+identity))
                    val stored=runCatching{java.time.Instant.parse(time.readFully().toString(Charsets.UTF_8))}.getOrNull()
                    stored?:java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).also{now->
                        val stream=time.startWrite()
                        try{stream.write(now.toString().toByteArray(Charsets.UTF_8));time.finishWrite(stream)}
                        catch(t:Throwable){time.failWrite(stream);throw t}
                    }
                }?:java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                NexusBookJoiner(temp,work.title,true,stop,{NexusPhoneBudget.spendable(directory)},modified).use{join->
                    for(volume in volumes){active(stop);join.add(files.getValue(volume.id),
                        if(chapterMembers)metadata(volume.metadata).getString("chapterTitle") else volume.name)}
                    join.finish()
                }
                run{
                    val retained=JSONObject()
                    for((index,volume) in volumes.withIndex()){
                        ZipFile(files.getValue(volume.id)).use{zip->
                            val entries=zip.entries().toList().filterNot{it.isDirectory}
                            require(entries.isNotEmpty())
                            val roster=JSONArray(entries.map{entry->
                                require(entry.size>=0&&entry.crc>=0&&entry.method in setOf(ZipEntry.STORED,ZipEntry.DEFLATED))
                                JSONObject().put("name",path(entry.name)).put("method",entry.method)
                                    .put("bytes",entry.size).put("crc",entry.crc)
                            })
                            retained.put(volume.id,JSONObject().put("kind","chapter-epub-v1")
                                .put("prefix","volumes/"+(index+1).toString().padStart(5,'0')+"/").put("entries",roster)
                                .put("retainedVolumeResourceRoster",!chapterMembers))
                        }
                    }
                    facts.put("archiveMembers",retained)
                }
            }else if(written&&members.all{it.method=="novel-text"}){
                val chapters=ordered(members,"chapterOrdinal")
                NovelEpubParser.writeEpubStreaming(temp.outputStream(),work.title,work.identity+"|"+work.edition,
                    chapters.map{metadata(it.metadata).getString("chapterTitle")},sourceLanguage="und"){i->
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
                        facts.put("archiveMembers",JSONObject().put(members.single().id,JSONObject().put("kind","whole-archive-v1")))
                        return listOf(Output(original,filename,"application/zip","Books",members.map{it.id},metadata=facts.toString()))
                    }
                }
                val reused=illustrated(members,files,temp,stop,retainedPages)
                if(reused.length()>0)facts.put("archiveMembers",reused)
            }else error("Incomplete or incompatible written book inventory")
            verifyArchive(temp,stop,written)
            active(stop)
            if(target.exists())require(target.delete())
            require(temp.renameTo(target))
            return listOf(Output(target,filename,if(written)"application/epub+zip" else "application/zip","Books",members.map{it.id},metadata=facts.toString()))
        }finally{temp.delete()}
    }

    /** Rehydrate an actual retained chapter package from its ordered,
     * complete local resources, only for the deterministic writer we own.
     * Exact final source SHA/byte verification remains the shared engine's
     * responsibility. A historical arbitrary EPUB compression layout is
     * never claimed identical merely because its content looks equivalent. */
    fun restoreArchiveMember(archive:File,member:JSONObject,target:File,stop:()->Boolean):Boolean{
        val kind=member.optString("kind")
        if(kind !in setOf("whole-archive-v1","chapter-epub-v1"))return false
        active(stop)
        val stage=File(target.parentFile,target.name+".book-restore.part")
        require(stage.canonicalFile.parentFile==target.parentFile?.canonicalFile)
        try{
            if(kind=="whole-archive-v1"){
                archive.inputStream().buffered().use{input->stage.outputStream().buffered().use{out->
                    val bytes=ByteArray(128*1024)
                    while(true){active(stop);val n=input.read(bytes);if(n<0)break;if(n>0)out.write(bytes,0,n)}
                }}
            }else{
                val prefix=member.getString("prefix")
                require(prefix.matches(Regex("volumes/[0-9]+/")))
                val rows=member.getJSONArray("entries")
                require(rows.length()>0)
                ZipFile(archive).use{zip->
                    val seen=hashSetOf<String>()
                    ZipOutputStream(stage.outputStream().buffered()).use{out->
                        for(i in 0 until rows.length()){
                            active(stop)
                            val row=rows.getJSONObject(i);val name=path(row.getString("name"))
                            val entry=zip.getEntry(prefix+name)?:return false
                            require(seen.add(name)&&!entry.isDirectory&&entry.size==row.getLong("bytes")&&entry.crc==row.getLong("crc"))
                            val compression=row.getInt("method")
                            require(compression in setOf(ZipEntry.STORED,ZipEntry.DEFLATED))
                            out.putNextEntry(ZipEntry(name).apply{
                                time=0L
                                if(compression==ZipEntry.STORED){this.method=ZipEntry.STORED;size=entry.size;compressedSize=size;crc=entry.crc}
                            })
                            val crc=CRC32();var count=0L;val buffer=ByteArray(128*1024)
                            zip.getInputStream(entry).use{input->
                                while(true){active(stop);val n=input.read(buffer);if(n<0)break;if(n==0)continue;out.write(buffer,0,n);crc.update(buffer,0,n);count+=n}
                            }
                            require(count==entry.size&&crc.value==entry.crc)
                            out.closeEntry()
                        }
                    }
                    // No extra resource from another version may silently
                    // remain outside the original chapter roster.
                    require(zip.entries().toList().filter{!it.isDirectory&&it.name.startsWith(prefix)}
                        .map{it.name.removePrefix(prefix)}.toSet()==seen)
                }
            }
            active(stop)
            val bytes=member.optLong("bytes",-1L)
            if(bytes>0&&stage.length()!=bytes)return false
            if(target.exists())require(target.delete())
            require(stage.renameTo(target))
            return true
        }finally{stage.delete()}
    }

    /** Rebuild a self-contained English reading component from its actual
     * certified resource bytes in a previously verified whole book. This is
     * a derived reading asset; its ZIP byte representation is deliberately
     * not claimed to be the original foreign package. */
    fun restoreEnglishChapter(archive:File,member:JSONObject,target:File,stop:()->Boolean):RetainedEnglishChapter?{
        val kind=member.optString("kind")
        if(kind !in setOf("english-whole-archive-v1","english-chapter-epub-v1"))return null
        val proof=NexusDownloadV11EnglishAdmission.sourceProof(member)?:return null
        val stage=File(target.parentFile,target.name+".english-reuse.part")
        require(stage.canonicalFile.parentFile==target.parentFile?.canonicalFile)
        try{
            if(kind=="english-whole-archive-v1"){
                // Only an EPUB can be a written assembly component.
                val sha=member.getString("sha256");val bytes=member.getLong("bytes")
                val digest=MessageDigest.getInstance("SHA-256");var count=0L
                archive.inputStream().buffered().use{input->stage.outputStream().buffered().use{out->
                    val buffer=ByteArray(128*1024)
                    while(true){active(stop);val n=input.read(buffer);if(n<0)break;if(n>0){out.write(buffer,0,n);digest.update(buffer,0,n);count+=n}}
                }}
                require(count==bytes&&p.hex(digest.digest())==sha)
            }else{
                val prefix=member.getString("prefix");require(prefix.matches(Regex("volumes/[0-9]+/")))
                val entries=member.getJSONArray("entries");require(entries.length()>0)
                val names=hashSetOf<String>()
                ZipFile(archive).use{source->ZipOutputStream(stage.outputStream().buffered()).use{out->
                    val order=(0 until entries.length()).map(entries::getJSONObject).sortedBy{if(it.optString("name")=="mimetype")0 else 1}
                    for(row in order){
                        active(stop)
                        val name=path(row.getString("name"));val actual=checkNotNull(source.getEntry(prefix+name))
                        require(names.add(name)&&!actual.isDirectory&&actual.size==row.getLong("bytes")&&actual.crc==row.getLong("crc"))
                        val expected=row.getString("sha256");require(p.sha.matches(expected))
                        val digest=MessageDigest.getInstance("SHA-256");val crc=CRC32();var count=0L
                        out.putNextEntry(ZipEntry(name).apply{time=0L;method=ZipEntry.STORED;size=actual.size;compressedSize=size;this.crc=actual.crc})
                        source.getInputStream(actual).use{input->
                            val buffer=ByteArray(128*1024)
                            while(true){active(stop);val n=input.read(buffer);if(n<0)break;if(n>0){out.write(buffer,0,n);digest.update(buffer,0,n);crc.update(buffer,0,n);count+=n}}
                        }
                        require(count==actual.size&&crc.value==actual.crc&&p.hex(digest.digest())==expected)
                        out.closeEntry()
                    }
                    require(source.entries().toList().filter{!it.isDirectory&&it.name.startsWith(prefix)}
                        .map{it.name.removePrefix(prefix)}.toSet()==names)
                }}
            }
            verifyArchive(stage,stop,true);active(stop)
            if(target.exists())require(target.delete())
            require(stage.renameTo(target))
            return RetainedEnglishChapter(target,proof.sha256,proof.bytes)
        }finally{stage.delete()}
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
    private fun illustrated(members:List<Member>,files:Map<String,File>,target:File,stop:()->Boolean,
                            retainedPages:Map<String,RetainedBookPage>):JSONObject{
        val exact=JSONObject()
        val allArchives=members.all{ext(it.name) in setOf("zip","cbz")}
        val retainedArchives=linkedMapOf<File,ZipFile>()
        try{ZipOutputStream(target.outputStream().buffered()).use{out->
            out.setLevel(0)
            if(allArchives){
                val volumes=ordered(members,"volumeOrdinal")
                for((v,member) in volumes.withIndex()){
                    active(stop)
                    appendIllustratedVolume(out,files.getValue(member.id),if(volumes.size>1)number(v+1)+"/" else "",stop)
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
                            active(stop)
                            val prefix=(if(grouped.size>1)number(volume)+"/" else "")+number(chapter)+"/"+number(i+1)
                            val retained=retainedPages[member.id]
                            if(retained==null){
                                val file=files.getValue(member.id)
                                file.inputStream().buffered().use{input->
                                    exact.put(member.id,writePage(out,prefix,input,ext(member.name),file.length(),null,stop))
                                }
                            }else{
                                val zip=retainedArchives.getOrPut(retained.archive.canonicalFile){ZipFile(retained.archive)}
                                val entry=checkNotNull(zip.getEntry(retained.path))
                                require(!entry.isDirectory&&entry.size==retained.bytes&&entry.crc>=0)
                                zip.getInputStream(entry).use{input->
                                    val observed=writePage(out,prefix,input,ext(retained.path),retained.bytes,entry.crc,stop)
                                    require(observed.getString("sha256")==retained.sha256){"Retained English book page changed"}
                                    if(retained.sourceSha256!=retained.sha256||retained.sourceBytes!=retained.bytes)
                                        observed.put("englishDerived",true).put("sourceSha256",retained.sourceSha256)
                                            .put("sourceBytes",retained.sourceBytes)
                                    exact.put(member.id,observed)
                                }
                            }
                        }
                    }
                }
            }
        }}finally{retainedArchives.values.forEach{it.close()}}
        return exact
    }
    private fun appendIllustratedVolume(out:ZipOutputStream,file:File,prefix:String,stop:()->Boolean){
        ZipFile(file).use{zip->
            val entries=zip.entries().toList().filterNot{it.isDirectory}
            val pictures=entries.filter{ext(it.name) in imageExtensions&&!it.name.startsWith("__MACOSX/")}
            require(pictures.isNotEmpty()&&pictures.map{it.name}.distinct().size==pictures.size)
            val byChapter=pictures.groupBy{path(it.name).substringBeforeLast('/',"")}
            for((chapterOrdinal,chapter) in byChapter.keys.sortedWith{a,b->BookArchive.compareNatural(a,b)}.withIndex()){
                val pages=byChapter.getValue(chapter).sortedWith{a,b->BookArchive.compareNatural(a.name,b.name)}
                for((pageOrdinal,page) in pages.withIndex()){
                    active(stop)
                    zip.getInputStream(page).use{input->
                        writePage(out,prefix+number(chapterOrdinal+1)+"/"+number(pageOrdinal+1),input,ext(page.name),page.size,page.crc,stop)
                    }
                }
            }
        }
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
        out.putNextEntry(ZipEntry(entry).apply{
            time=0L
            // Verified archived pages already have their exact size and CRC.
            // Write directly as STORED, avoiding the deflater and another
            // checksum pass solely for ZIP headers. Original image bytes are
            // unchanged and ZIP CRC is independently checked below.
            if(expectedCrc!=null){method=ZipEntry.STORED;size=expected;compressedSize=expected;this.crc=expectedCrc}
        })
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
        for(i in 0 until spine.length){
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
        require(!audioBook(m.optString("audioKind")))
        val artist=m.optString("artist").takeIf{it.isNotBlank()}?:observed.optString("artist").takeIf{it.isNotBlank()}
        val outputName=path(member.name).substringAfterLast('/')
        return Output(file,outputName,observed.optString("mime",member.mime),"Audio",listOf(member.id),
            path(if(artist==null)outputName else clean(artist)+"/"+outputName),m.toString())
    }

    /** Validate the same complete package roster before either staged
     * production or exact shared-resource membership is admitted. */
    internal fun validatePackageDeclarations(work:Work){
        require(work.module in setOf("Games","3D Assets")&&work.completeInventory)
        val meta=metadata(work.metadata)
        val resources=work.members.associateBy{it.id}
        val dependencies=meta.optJSONArray("resolvedDependencies")?:JSONArray()
        require(meta.optBoolean("dependencyDeclarationsResolved",!meta.has("dependencies"))){"Source dependency declarations remain unresolved"}
        if(meta.optBoolean("requiresDependencies"))require(dependencies.length()>0){"Source has unresolved required dependencies"}
        if(work.module=="Games"&&gameUpdate(work)){
            require(meta.optString("baseEdition").isNotBlank()&&meta.optString("platform").isNotBlank()&&dependencies.length()>0){
                "The update lacks its exact base-edition, platform and verified dependency declarations"
            }
        }
        for(i in 0 until dependencies.length()){
            val dep=dependencies.getJSONObject(i)
            if(dep.optString("scope")=="base")continue
            val required=resources[dep.getString("memberId")]
                ?:error("Required dependency is not in the exact package")
            require(required.sha256!=null&&required.sha256==dep.getString("sha256")){"Dependency identity/version not verified"}
            if(dep.has("version"))require(metadata(required.metadata).optString("version")==dep.getString("version"))
        }
        val paths=hashSetOf<String>()
        for(member in work.members)require(paths.add(path(member.relativePath).lowercase(Locale.ROOT))){"Conflicting package paths"}
    }
    private fun packageOutputs(work:Work,files:Map<String,File>,stop:()->Boolean):List<Output>{
        val meta=metadata(work.metadata)
        val series=meta.optString("seriesTitle").takeIf{it.isNotBlank()}?:meta.optString("series").takeIf{it.isNotBlank()}
        val game=meta.optString("gameTitle").takeIf{it.isNotBlank()}?:work.title
        val group=if(series==null||series==game)clean(game) else clean(series)+"/"+clean(game)
        validatePackageDeclarations(work)
        val packageGroup=if(work.module=="Games")group+"/"+clean(work.edition)+"-"+key(work.identity+"\n"+work.edition).take(12) else group
        return work.members.filter{it.id in files}.map{member->
            active(stop);val exact=files.getValue(member.id)
            val relative=path(member.relativePath)
            val authored=metadata(member.metadata)
            val facts=JSONObject(meta.toString()).put("member",authored).put("relativePath",relative)
                .put("installationVerified",false).put("renderingVerified",false)
            // The common engine already hashed this exact staged original.
            // Retain typed identity/layout here and bind its actual SHA/extent
            // from the verified publication receipt in the common ledger.
            facts.put("verifiedResource",JSONObject().put("bytes",exact.length())
                .put("memberId",member.id).put("relativePath",relative).apply{
                    member.sha256?.let{put("declaredSha256",it)}
                    authored.optString("resourceIdentity").takeIf{it.isNotBlank()}?.let{put("identity",it)}
                    authored.optString("version").takeIf{it.isNotBlank()}?.let{put("version",it)}
                    if(authored.has("compatibility"))put("compatibility",authored.get("compatibility"))
                    put("requiredRelativePath",authored.optBoolean("requiredRelativePath",true))
                })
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
            Output(exact,relative.substringAfterLast('/'),member.mime,work.module,listOf(member.id),path(packageGroup+"/"+relative),facts.toString())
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
