package com.azrael.galleryflow

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

internal data class AdaptiveCard(val url: String, val title: String, val preview: String? = null)
internal data class AdaptiveCandidate(
    val url: String,
    val page: String,
    val kind: MediaKind,
    val advertisedWidth: Int? = null,
    val responsive: Boolean = false,
    val fileFormat: AdaptiveFileFormat? = null
)
internal data class AdaptiveOriginal(
    val candidate: AdaptiveCandidate,
    val mime: String,
    val width: Int? = null,
    val height: Int? = null,
    val expectedBytes: Long? = null,
    val observedTag:String? = null,
    /** Effective URL positively observed by the protected V11 format probe,
     * not a new selected source or a claim of whole-file digest. */
    val effectiveAddress:String? = null
)
internal data class AdaptiveRecipe(
    val listingSelector: String?,
    val originalSelector: String,
    val kind: MediaKind,
    val fileArea: String? = null
)
internal data class AdaptiveCatalog(
    val title: String,
    val recipe: AdaptiveRecipe,
    val entries: List<AdaptiveCard>,
    val next: String?,
    val samples: Int,
    val routes:Map<String,AdaptiveRecipe> = entries.associate{it.url to recipe},
    // A representative route for an unsampled card is only a provisional
    // dispatch hint. It is not evidence about that card's original.
    val verifiedRoutes:Set<String> = if(entries.size==1&&samples==1)setOf(entries.single().url) else emptySet(),
    // null next with a blocked continuation means retry *this* page.
    val continuationBlocked:Boolean=false,
    val explicitEnd:Boolean=false
)
internal data class AdaptiveAlbum(
    val title: String,
    val recipe: AdaptiveRecipe,
    val originals: List<AdaptiveOriginal>,
    val pages: List<String>,
    // A selected original can prove its own procedure without establishing
    // that the new procedure is valid for other catalogue entries.
    val promoteRecipe:Boolean=true
)

internal interface AdaptiveEvidence {
    fun remainingRequests():Int=AdaptiveProviderTransport.MAX_REQUESTS
    fun page(address: String): Document
    fun rendered(address: String): Document? = null
    fun verify(candidate: AdaptiveCandidate): AdaptiveOriginal?
}

internal class AdaptiveInspectionLimit:AdapterException("Provider exceeded the inspection request limit")

/** One catalog-or-album call only. Competing selectors often propose the
 * same 50 originals again after a later representative fails. Reusing the
 * actual complete positive observation avoids spending the network budget
 * on it twice. A changed address, signed query, source page, size assertion,
 * format or kind is a different probe. No response bytes or failed probes
 * are retained, and a later discovery or acquisition starts from scratch. */
internal class AdaptiveProbePass(private val transport:AdaptiveEvidence,private val active:()->Boolean):
    AdaptiveEvidence by transport{
    private val observed=HashMap<AdaptiveCandidate,AdaptiveOriginal>()
    override fun verify(candidate:AdaptiveCandidate):AdaptiveOriginal?{
        if(!active()||Thread.currentThread().isInterrupted)throw SyncCancelledException()
        observed[candidate]?.let{return it}
        val result=transport.verify(candidate)?:return null
        if(observed.size<AdaptiveProviderTransport.MAX_REQUESTS)observed[candidate]=result
        return result
    }
}

/**
 * Learn selectors from the observed page structure, then corroborate them
 * against selected detail pages and the actual published media response.
 * The transport and persistent recipe history are owned by the caller.
 */
internal class AdaptiveProviderEngine(
    private val evidence: AdaptiveEvidence,
    private val requestedArea:String?=null,
    private val sameProvider: (String) -> Boolean
) {
    private var catalogueContinuation:((Document)->Continuation)?=null
    internal fun useCatalogueContinuation(observe:(Document)->Continuation)=apply{catalogueContinuation=observe}

    private fun allowed(recipe:AdaptiveRecipe):Boolean=
        requestedArea==null||com.azrael.pixivdumpsync.AdaptiveProviderRouting.accepts(
            requestedArea,recipe.kind,recipe.fileArea)

    fun catalog(
        address: String,
        saved: List<AdaptiveRecipe>,
        progress: (String) -> Unit = {},
        continuation:Boolean=false
    ): AdaptiveCatalog {
        val page = evidence.page(address)
        // A bare site may direct visitors to its public home page. A selected
        // feed or pagination URL cannot quietly become another feed on redirect.
        val root=!continuation&&URI(address).let{it.rawPath.orEmpty() in setOf("","/")&&it.rawQuery==null}
        if(!AdaptiveProviderUrl.samePublisher(address,page.location())||!GalleryListing.retainable(page.location())||
            !root&&!AdaptiveProviderUrl.sameSelection(address,page.location()))
            throw AdapterException("Provider redirected away from the requested continuation")
        val eligible=saved.filter(::allowed)
        val attempted = findCatalog(page,eligible,progress)
            ?: renderedPage(page)?.let { findCatalog(it,eligible,progress) }
        return attempted ?: throw AdapterException(
            "No catalog or selected media route could be verified. " +
                "The provider may require a connected session or an explicitly marked original.")
    }

    fun album(
        root: String,
        address: String,
        saved: List<AdaptiveRecipe>,
        allowRepair:Boolean=true
    ): AdaptiveAlbum {
        val page = evidence.page(address)
        if(!sameProvider(page.location())||!AdaptiveProviderUrl.sameSelection(address,page.location()))
            throw AdapterException("Provider redirected away from the selected item")
        var incomplete: CandidateCountMismatch? = null
        fun verifyAlbum(document: Document): AdaptiveAlbum? = try {
            findAlbum(root,document,saved.filter(::allowed),allowRepair)
        } catch (failure: CandidateCountMismatch) {
            incomplete = failure
            null
        }
        val attempted = verifyAlbum(page) ?: renderedPage(page)?.let(::verifyAlbum)
        if (attempted == null) incomplete?.let { throw AdapterException(it.message.orEmpty()) }
        return attempted ?: throw AdapterException(
            "No verified originals for this selection. The last working provider recipe was retained.")
    }

    private fun findCatalog(
        page: Document,
        saved: List<AdaptiveRecipe>,
        progress: (String) -> Unit
    ): AdaptiveCatalog? {
        fun listing(recipe:AdaptiveRecipe,cards:List<AdaptiveCard>,samples:Set<String>,
                    routes:Map<String,AdaptiveRecipe> = cards.associate{it.url to recipe}):AdaptiveCatalog {
            val continuation=next(page,catalog=true)
            return AdaptiveCatalog(title(page),recipe,cards,continuation.address,samples.size,
                routes,samples,continuation.blocked,continuation.explicitEnd)
        }
        val detailPages = mutableMapOf<String, Document?>()
        val renderedDetails = mutableMapOf<String, Document?>()
        fun detail(card: AdaptiveCard): Sequence<Document> = sequence {
            if (card.url !in detailPages) {
                if (detailPages.size >= MAX_CATALOG_SAMPLES) return@sequence
                detailPages[card.url] = availablePage(card.url)?.takeIf{
                    sameProvider(it.location())&&AdaptiveProviderUrl.sameSelection(card.url,it.location())
                }
            }
            val initial = detailPages[card.url] ?: return@sequence
            yield(initial)
            if (card.url !in renderedDetails) renderedDetails[card.url] = renderedPage(initial)
            renderedDetails[card.url]?.let { yield(it) }
        }
        var restricted=false
        fun sample(all:List<AdaptiveCard>):List<AdaptiveCard>{
            // Never probe the default item of a fragment-labelled selection
            // or use expiring links to learn a recurring catalogue recipe.
            val cards=all.filter{GalleryListing.retainable(it.url)}
            if(cards.size!=all.size)restricted=true
            if(cards.size<=3)return cards
            val representatives=listOf(cards.first(),cards[cards.size/2],cards.last())
            if(cards.size>MAX_CATALOG_SAMPLES)return representatives
            // Account for actual payload fan-out, not just listing length.
            // Eight 30-photo entries used to require MORE probes than nine.
            // Keep each sampled selection complete and every other card
            // provisional, to be verified independently on selection.
            val estimated=representatives.maxOf{card->
                val doc=detail(card).firstOrNull()
                if(doc==null)MAX_ALBUM_ORIGINALS else if(doc.selectFirst(STRUCTURED)!=null)
                    MAX_ALBUM_ORIGINALS
                else doc.select("img,video,source,a[download],a[rel~=original],[data-download-url],[data-file-url]").size
            }
            return if((estimated.toLong()+1L)*cards.size <= evidence.remainingRequests()/2)cards
                else representatives
        }
        val title = title(page)
        progress("Testing publisher media")
        for (recipe in saved) {
            val selector = recipe.listingSelector
            if (selector == null) {
                if (findVerified(page, recipe, completeSelection=true) != null)
                    return AdaptiveCatalog(title, recipe, listOf(AdaptiveCard(page.location(), title)), null, 1,
                        verifiedRoutes=setOf(page.location()))
            } else {
                val cards = cards(page, selector)
                val samples = sample(cards)
                if (samples.isNotEmpty() && samples.all { card ->
                        detail(card).any { findVerified(it, recipe, completeSelection=true) != null }
                    })
                    return listing(recipe,cards,samples.map{it.url}.toSet())
            }
        }
        val discoveredSelectors=listingSelectors(page)
        for (selector in discoveredSelectors) {
            val cards = cards(page, selector)
            val samples = sample(cards)
            if (samples.isEmpty()) continue
            val recipe = detail(samples.first()).flatMap(::learnOriginal).firstOrNull { candidate ->
                samples.drop(1).all { card -> detail(card).any { findVerified(it, candidate, completeSelection = true) != null } }
            } ?: continue
            if (requestedArea==null && saved.isNotEmpty() && saved.none { it.kind == recipe.kind && it.fileArea == recipe.fileArea }) continue
            return listing(recipe.copy(listingSelector=selector),cards,samples.map{it.url}.toSet())
        }
        // Some real catalogues have several detail layouts (for example
        // older image albums and newer image albums). A single selector
        // need not succeed on every representative detail. When the request
        // budget fits, inspect every small-page entry; otherwise persist only
        // exact sampled routes. Other cards have provisional dispatch hints
        // and must independently resolve inside the selected module.
        if(requestedArea!=null){
            for(selector in discoveredSelectors){
                val entries=cards(page,selector)
                if(entries.size<2)continue
                val selected=sample(entries)
                if(selected.isEmpty())continue
                val verified=linkedMapOf<String,AdaptiveRecipe>()
                for(card in selected){
                    val candidate=detail(card).flatMap(::learnOriginal).firstOrNull()
                        ?:break
                     verified[card.url]=candidate.copy(listingSelector=selector)
                }
                if(verified.size!=selected.size)continue
                 val primary=verified.values.first()
                val routes=entries.associate{it.url to (verified[it.url]?:primary)}
                return listing(primary,entries,verified.keys.toSet(),routes)
            }
        }
        if(restricted)throw AdapterException(AdaptiveGalleryAdapter.PRIVATE_SELECTION)
        // A catalog that has changed must still be a catalog. An unrelated
        // cover or video on the new home page must never replace its recipe.
        if (saved.isEmpty() || saved.any { it.listingSelector == null }) {
            val original = learnOriginal(page).firstOrNull()
            if (original != null && (saved.isEmpty() || saved.any{
                    it.kind==original.kind&&it.fileArea==original.fileArea
                }))
                return AdaptiveCatalog(title, original,
                    listOf(AdaptiveCard(page.location(), title)), null, 1,
                    verifiedRoutes=setOf(page.location()))
        }
        return null
    }

    private fun findAlbum(
        root: String,
        page: Document,
        saved: List<AdaptiveRecipe>,
        allowRepair:Boolean
    ): AdaptiveAlbum? {
        var mismatch: CandidateCountMismatch? = null
        fun complete(recipe: AdaptiveRecipe): AdaptiveAlbum? = try {
            completeAlbum(page, recipe)
        } catch (e: CandidateCountMismatch) {
            mismatch = e
            null
        }
        for (recipe in saved) {
            val complete = complete(recipe)
            if (complete != null) return complete
        }
        if(!allowRepair){
            mismatch?.let{throw it}
            return null
        }
        val listingSelector = saved.firstOrNull()?.listingSelector
        // Corroboration is optional for an already fully verified selected
        // album. A temporary publisher denial on a different listing/detail
        // must not erase the selected album or become a global procedure.
        fun corroborates(candidate:AdaptiveRecipe):Boolean{
            if(listingSelector==null)return root==page.location()
            return try{
                val listing=availablePage(root)?:return false
                val entries=cards(listing,listingSelector).ifEmpty{
                    renderedPage(listing)?.let{cards(it,listingSelector)}.orEmpty()
                }
                val other=entries.firstOrNull{!AdaptiveProviderUrl.sameSelection(page.location(),it.url)}
                    ?.let{detailPage(it.url)}?:return false
                findVerified(other,candidate,completeSelection=true)!=null
            }catch(_:AdaptiveInspectionLimit){
                // Optional evidence for promoting a new shared selector
                // must not discard the already-complete owner selection.
                if(Thread.currentThread().isInterrupted)throw SyncCancelledException()
                false
            }catch(e:HttpStatusException){
                if(Thread.currentThread().isInterrupted)throw SyncCancelledException()
                false
            }
        }
        for (raw in candidateRules(page).filter(::allowed)) {
            val candidate=if(raw.kind==MediaKind.FILE&&raw.fileArea==null){
                val verified=findVerified(page,raw)?:continue
                raw.copy(fileArea=verified.candidate.fileFormat?.let(::selectedFileArea))
            }else raw
            if(!allowed(candidate))continue
            if (requestedArea==null && saved.isNotEmpty() && saved.none { it.kind == candidate.kind && it.fileArea == candidate.fileArea }) continue
            // The selected album must be complete on its own evidence.
            // A second independent detail is required only for promotion
            // of a replacement procedure to the persistent provider bank.
            val recipe=candidate.copy(listingSelector=listingSelector)
            val album=complete(recipe)?:continue
            return album.copy(promoteRecipe=corroborates(candidate))
        }
        mismatch?.let { throw it }
        return null
    }

    private fun completeAlbum(first: Document, recipe: AdaptiveRecipe): AdaptiveAlbum? {
        val pages = linkedSetOf<String>()
        val memberships=hashSetOf<String>()
        val originals = linkedMapOf<String, AdaptiveOriginal>()
        var page = first
        var fileArea = recipe.fileArea
        fun verifiedPage(document: Document): Pair<Map<String,AdaptiveOriginal>,String?>? {
            val candidates=originals(document,recipe)
            if(candidates.isEmpty())return null
            val accepted=linkedMapOf<String,AdaptiveOriginal>()
            var area=fileArea
            val prior=originals.keys.withIndex().associate{it.value to it.index}
            var lastRetained=-1
            for(candidate in candidates){
                val identity=mediaIdentity(candidate.url)
                val retained=prior[identity]
                if(retained!=null){
                    // A publisher may repeat the last few originals at a
                    // page boundary. That overlap is an ordered prefix, not
                    // a licence to reorder the selected album or hide gaps.
                    if(accepted.isNotEmpty()||retained<=lastRetained)return null
                    lastRetained=retained
                    continue
                }
                if(identity in accepted)return null
                if(originals.size+accepted.size>=MAX_ALBUM_ORIGINALS)
                    throw AdapterException("Album exceeds the original verification limit")
                val verified=verify(candidate)?:return null
                if(recipe.kind==MediaKind.FILE){
                    val candidateArea=verified.candidate.fileFormat?.let(::selectedFileArea)?:return null
                    if(area==null)area=candidateArea
                    if(candidateArea!=area)return null
                }
                accepted[identity]=verified
            }
            // An advancing URL is not evidence of another page. Some
            // publishers return the first screen for every stale cursor.
            // Try that exact continuation rendered, never claim its end.
            val membership=GalleryListing.membership(candidates.asSequence().map{it.url})
            if((accepted.isEmpty()||!memberships.add(membership))&&
                !next(document,catalog=false).explicitEnd)return null
            return accepted to area
        }
        while (true) {
            if (!sameProvider(page.location())||!pages.add(page.location()) || pages.size > MAX_ALBUM_PAGES)
                throw AdapterException("Album pagination could not be completed")
            val verified=verifiedPage(page)?:if(pages.size>1){
                // Static HTML may expose stale signed originals. Retry the
                // exact continuation after rendering, without retaining any
                // partially verified static candidates or changing albums.
                val rendered=renderedPage(page,originals.keys)?:return null
                if(rendered.location()!=page.location())return null
                val result=verifiedPage(rendered)?:return null
                page=rendered
                result
            }else return null
            originals.putAll(verified.first)
            fileArea=verified.second
            if (recipe.kind !in setOf(MediaKind.IMAGE, MediaKind.FILE)) break
            val cursor=next(page,catalog=false)
            if(cursor.blocked)throw AdapterException("Album continuation unsupported; selection incomplete")
            val address=cursor.address?:break
            val continuation=availablePage(address)?:return null
            if(!sameProvider(continuation.location())||
                !sameCursor(address,continuation.location()) ||
                !paginationSibling(first.location(),continuation.location()))return null
            page=continuation
        }
        if(recipe.kind==MediaKind.IMAGE){
            for(advertised in advertisedCounts(first)+beforeRender[first]?.counts.orEmpty()){
                if(originals.size!=advertised)
                    throw CandidateCountMismatch("Publisher lists $advertised photos. Verified ${originals.size}.")
            }
        }
        val confirmed = if (recipe.kind == MediaKind.FILE) recipe.copy(fileArea = fileArea) else recipe
        return AdaptiveAlbum(title(first), confirmed, originals.values.toList(), pages.toList())
    }

    private fun renderedPage(page:Document,prior:Set<String> = emptySet()):Document?{
        val address=page.location()
        val rendered=evidence.rendered(address)?.takeIf{
            sameProvider(it.location())&&AdaptiveProviderUrl.sameSelection(address,it.location())
        }?:return null
        // The browser's ordinary compact stream groups links before pictures.
        // Only its separate, inert projection preserves their actual DOM order.
        // Never interpret this internal marker on a publisher HTTP document.
        rendered.selectFirst("nexus-picture-order[data-members]")?.let{marker->
            val ordered=org.jsoup.Jsoup.parseBodyFragment(marker.attr("data-members"),rendered.location())
            htmlObserved[rendered]=readHtmlPictures(ordered)
        }
        // Never turn failure of one published member into success by
        // switching to a compact DOM containing only the cover.
        val initial=structured(page)
        if(initial.explicitGallery||initial.videos.isNotEmpty()){
            val current=structured(rendered)
            if(initial.explicitGallery){
                val claims=htmlPictures(page)
                if(!claims.complete||!coversDeclarations(initial.images,claims))return null
            }
            if(initial.explicitGallery&&(!current.explicitGallery||
                    !sameMembers(initial.images,current.images)))return null
            if(initial.videos.isNotEmpty()&&!sameMembers(initial.videos,current.videos))return null
        }
        if(!initial.explicitGallery&&initial.videos.isEmpty()){
            val known=htmlPictures(page)
            if(!known.complete)return null
            if(known.mixed || known.multiple){
                val current=htmlPictures(rendered)
                if(!current.complete)return null
                // A stale continuation can replay the previous page. Those
                // exact originals were already verified; they need not be
                // repeated in a fresh continuation of this same album.
                val required=if(known.mixed||prior.isEmpty())known.members
                    else known.members.filterNot{mediaIdentity(it.url) in prior}
                if(current.members.size<required.size)return null
                // Some sites replace every stale static photo URL when
                // rendering this exact detail. Keep that recovery, but never
                // let the same surviving prefix mask missing or reordered
                // originals. Mixed link/image claims always require identity.
                val old=required.mapTo(hashSetOf()){mediaIdentity(it.url)}
                if((known.mixed||current.members.any{mediaIdentity(it.url) in old})&&
                    !includesInOrder(current.members,required))return null
            }
        }
        // The compact DOM need not carry the original title, meta tags,
        // or a pending load-more control. Retain the publisher's evidence,
        // not the full HTTP document, for this exact rendering only.
        fun cursor(catalog:Boolean)=try{
            if(catalog)catalogueContinuation?.invoke(page)?:continuation(page,true,sameProvider)
            else continuation(page,false,sameProvider)
        }catch(_:AdapterException){Continuation(blocked=true)}
        beforeRender[rendered]=PageProof(advertisedCounts(page),cursor(false),cursor(true))
        return rendered
    }

    private fun availablePage(url: String): Document? = try {
        evidence.page(url)
    } catch (e: HttpStatusException) {
        if (e.code !in setOf(404, 410)) throw e
        null
    }

    private fun detailPage(url: String, recipe: AdaptiveRecipe? = null): Document? {
        val page = availablePage(url) ?: return null
        if(!sameProvider(page.location())||!AdaptiveProviderUrl.sameSelection(url,page.location()))return null
        // A cover or another unrelated candidate does not prove that the
        // learned album continuation exists in the static response.
        val hasOriginals = if (recipe == null)
            candidateRules(page).any { originals(page, it).isNotEmpty() }
        else originals(page, recipe).isNotEmpty()
        if (hasOriginals) return page
        return renderedPage(page) ?: page
    }

    private fun selectedFileArea(format:AdaptiveFileFormat):String=
        if(format==AdaptiveFileFormat.PDF&&requestedArea=="COMICS")"COMICS" else format.area

    private fun verify(candidate: AdaptiveCandidate): AdaptiveOriginal? = try {
        evidence.verify(candidate)?.takeIf{original->
            // PDF is an input to actual conversion, not the book output.
            // A selected comic ZIP still needs complete image-member evidence.
            when(requestedArea){
                "BOOKS"->original.candidate.fileFormat in setOf(AdaptiveFileFormat.EPUB,AdaptiveFileFormat.PDF)
                "COMICS"->original.candidate.kind==MediaKind.IMAGE||
                    original.candidate.fileFormat in setOf(AdaptiveFileFormat.CBZ,AdaptiveFileFormat.PDF)
                else->true
            }
        }
    } catch (e: HttpStatusException) {
        if (e.code !in setOf(404, 410)) throw e
        null
    }


    private fun findVerified(page: Document, rule: AdaptiveRecipe,
                             completeSelection: Boolean = false): AdaptiveOriginal? {
        // A newly learned image procedure must reproduce the complete
        // representative album, not merely its first valid payload.
        // Ordinary scans of a previously learned procedure retain the
        // bounded quick probe; actual acquisition always verifies the set.
        if (completeSelection && rule.kind in setOf(MediaKind.IMAGE, MediaKind.FILE)) {
            return try {
                completeAlbum(page, rule)?.originals?.firstOrNull()
            } catch (_: CandidateCountMismatch) {
                null
            }
        }
        val candidates=originals(page,rule)
        if(rule.kind!=MediaKind.FILE)return candidates.firstOrNull()?.let(::verify)
        if(candidates.isEmpty()||candidates.size>MAX_ALBUM_ORIGINALS)return null
        val verified=candidates.map{verify(it)?:return null}
        val areas=verified.map{it.candidate.fileFormat?.let(::selectedFileArea)}.distinct()
        if(areas.size!=1||areas.single()==null||
            rule.fileArea!=null&&rule.fileArea!=areas.single())return null
        return verified.first()
    }

    private fun learnOriginal(page: Document): Sequence<AdaptiveRecipe> =
        candidateRules(page).filter(::allowed).mapNotNull{rule->
            val verified=findVerified(page,rule,completeSelection=true)?:return@mapNotNull null
            val learned=if(rule.kind==MediaKind.FILE)rule.copy(fileArea=verified.candidate.fileFormat?.let(::selectedFileArea))
                else rule
            learned.takeIf(::allowed)
        }

    private fun candidateRules(page: Document): Sequence<AdaptiveRecipe> = sequence {
        val links=page.select(FILE_LINKS).filterNot(::ignored)
        val declarations=links.map{fileHints(it,page.location())}
        val hints=declarations.flatten()
        if(hints.isNotEmpty()){
            // Conflicting filename/MIME declarations must never disappear
            // from the evidence and allow a fallback to a cover image.
            if(declarations.none{it.size>1}&&hints.map(::selectedFileArea).distinct().size==1)
                yield(AdaptiveRecipe(null,FILE_LINKS,MediaKind.FILE,selectedFileArea(hints.first())))
            if(requestedArea !in setOf("VIDEOS","ADULT","HENTAI"))return@sequence
        }
        if(links.any{it.hasAttr("download")||it.hasAttr("data-download-url")||
            it.hasAttr("data-file-url")||it.attr("rel")=="original"})
            yield(AdaptiveRecipe(null,FILE_LINKS,MediaKind.FILE))
        val imageScopes = page.select("img").asSequence()
            .filter { image(it, page.location()) != null }
            .take(32)
            .flatMap { scopes(it).asSequence() }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(8)
        for ((scope, _) in imageScopes) yield(AdaptiveRecipe(null, "$scope img", MediaKind.IMAGE))
        if (imageScopes.isNotEmpty()) yield(AdaptiveRecipe(null, "main img, article img", MediaKind.IMAGE))
        if(htmlPictures(page).let{it.mixed&&it.complete})
            yield(AdaptiveRecipe(null, MIXED_PICTURES, MediaKind.IMAGE))
        if (page.selectFirst(STRUCTURED) != null){
            yield(AdaptiveRecipe(null, STRUCTURED, MediaKind.IMAGE))
            yield(AdaptiveRecipe(null, STRUCTURED_VIDEO, MediaKind.VIDEO))
        }
        if (page.selectFirst(EXPLICIT_LINKS) != null)
            yield(AdaptiveRecipe(null, EXPLICIT_LINKS, MediaKind.IMAGE))
        for (kind in listOf(MediaKind.ARCHIVE, MediaKind.VIDEO)) {
            val selector = if (kind == MediaKind.VIDEO)
                "video, a[download][href], a[rel~=original][href], a[data-download-url], button[data-download-url]"
                else "a[download][href], a[rel=original][href]"
            yield(AdaptiveRecipe(null, selector, kind))
        }
    }

    private fun listingSelectors(page: Document): List<String> =
        page.select("a[href]").asSequence()
            .filter { card(it, page.location()) != null }.take(MAX_DISCOVERY_CARDS)
            .flatMap { scopes(it).asSequence() }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
            .map { "${it.key} a[href]" }.take(8)

    private fun scopes(element: Element): List<String> =
        generateSequence(element.parent()) { it.parent() }.take(4).mapNotNull { parent ->
            val tag = parent.normalName()
            if (tag in setOf("body", "html", "#root")) return@mapNotNull null
            val id = parent.id().takeIf { CSS_TOKEN.matches(it) }
            val cssClass = parent.classNames().firstOrNull { CSS_TOKEN.matches(it) }
            when {
                id != null -> "$tag#$id"
                cssClass != null -> "$tag.$cssClass"
                tag in setOf("main", "article", "figure", "section") -> tag
                else -> null
            }
        }.distinct().toList()

    /** Observe the exact previously verified listing scope without fetching
     * or asserting that any selected original is available. Used to decide
     * whether a generic catalogue observation missed publisher rows. */
    internal fun observedCards(page:Document,saved:List<AdaptiveRecipe>):List<AdaptiveCard> =
        saved.filter(::allowed).mapNotNull{it.listingSelector}.distinct()
            .flatMap{cards(page,it)}.filter{GalleryListing.retainable(it.url)}.distinctBy{it.url}
    internal fun observedListing(page:Document,saved:List<AdaptiveRecipe>):Set<String> =
        observedCards(page,saved).map{it.url}.toSet()

    private fun cards(page: Document, selector: String): List<AdaptiveCard> {
        // Discovery sampling is bounded independently of catalogue emission.
        // Never report a complete page after silently discarding its tail.
        return page.select(selector).asSequence().mapNotNull { card(it, page.location()) }
            .distinctBy { it.url }.toList()
    }

    private fun card(anchor: Element, page: String): AdaptiveCard? {
        val rel = anchor.attr("rel").lowercase().split(Regex("\\s+"))
        if (ignored(anchor) || anchor.hasAttr("download") ||
            rel.any { it in setOf("next", "prev", "original") }) return null
        // Text catalogues are accepted only in repeated content records,
        // never as arbitrary navigation or prose links. Media corroboration
        // of the selected records is still mandatory.
        val illustrated = anchor.selectFirst("img, picture") != null
        val contentRecord = anchor.closest("article,li,tr,[itemprop=url]") != null &&
            anchor.closest("main,section,article,[role=main]") != null
        if (!illustrated && !contentRecord) return null
        val href=anchor.attr("href")
        val resource=AdaptiveProviderUrl.resolve(page,href)?:return null
        if (resource == page || !sameProvider(resource) || mediaFile(resource) || paginationSibling(page,resource))
            return null
        // resolve() intentionally strips fragments for transport. Preserve
        // item selectors here so the durable catalogue gate can reject them.
        val url=if('#' in href)resource+"#"+href.substringAfter('#') else resource
        val title = anchor.text().ifBlank { anchor.attr("title") }
            .ifBlank { anchor.selectFirst("img[alt]")?.attr("alt").orEmpty() }
            .trim().take(180)
        // A listing image is evidence only for presentation, never an original.
        val preview = anchor.selectFirst("img")?.let { image ->
            sequenceOf("data-src", "data-lazy-src", "data-original", "src")
                .map { image.attr(it) }
                .mapNotNull { AdaptiveProviderUrl.resolve(page, it) }
                .firstOrNull()
        }
        return if (title.isBlank()) null else AdaptiveCard(url, title, preview)
    }

    private fun originals(page: Document, rule: AdaptiveRecipe): List<AdaptiveCandidate> {
        val url = page.location()
        // Apply the same specialist evidence gate to cached and newly
        // learned selectors. A previously valid image recipe may otherwise
        // silently acquire the cover of a newly published specialist file.
        val declarations=page.select(FILE_LINKS).asSequence()
            .filterNot(::ignored).map{fileHints(it,url)}.filter{it.isNotEmpty()}.toList()
        if(declarations.isNotEmpty()&&rule.kind!=MediaKind.VIDEO){
            if(rule.kind!=MediaKind.FILE||declarations.any{it.size>1})return emptyList()
            val areas=declarations.flatten().map(::selectedFileArea).distinct()
            if(areas.size!=1||rule.fileArea!=null&&rule.fileArea!=areas.single())return emptyList()
        }
        val published=if(rule.kind==MediaKind.IMAGE||rule.kind==MediaKind.VIDEO)structured(page) else null
        if(rule.kind==MediaKind.IMAGE&&published!=null&&published.videos.isNotEmpty()&&
            published.images.isEmpty())return emptyList()
        if(rule.kind==MediaKind.VIDEO&&published!=null&&published.explicitGallery&&
            published.videos.isEmpty())return emptyList()
        val declared=if(rule.kind==MediaKind.IMAGE)htmlPictures(page) else null
        if(declared!=null&&!declared.complete)return emptyList()
        if(declared!=null&&published?.explicitGallery==true&&
            !coversDeclarations(published.images,declared))return emptyList()
        if(rule.originalSelector==MIXED_PICTURES)
            return declared?.takeIf{it.mixed&&(published?.explicitGallery!=true||
                sameMembers(it.members,published.images))}?.members.orEmpty()
        if(rule.originalSelector==STRUCTURED)
            return published?.images?.takeIf{rule.kind==MediaKind.IMAGE&&
                coversDeclarations(it,declared)}.orEmpty()
        if(rule.originalSelector==STRUCTURED_VIDEO)
            return published?.videos?.takeIf{rule.kind==MediaKind.VIDEO}.orEmpty()
        val found = page.select(rule.originalSelector).asSequence().filterNot(::ignored)
            .mapNotNull { node ->
                when (rule.kind) {
                    MediaKind.FILE -> explicitFile(node,url)
                    MediaKind.IMAGE -> if (node.normalName() == "a") explicitImage(node, url) else image(node, url)
                    MediaKind.ARCHIVE -> media(node.attr("href"), url, rule.kind)
                        ?.takeIf { ARCHIVE.containsMatchIn(URI(it.url).path.orEmpty()) ||
                            ARCHIVE.containsMatchIn(node.attr("download")) || node.attr("type") == "application/zip" }
                    MediaKind.VIDEO -> {
                        val variants = if (node.normalName() == "video")
                            (listOf(node) + node.select("source[src]")).mapNotNull { source ->
                                video(source, source.attr("src"), url)
                            } else listOfNotNull(video(node,fileLink(node),url))
                        variants.distinctBy { it.url }.singleOrNull()
                    }
                }
            }.distinctBy { mediaIdentity(it.url) }.take(MAX_ALBUM_ORIGINALS + 1).toList()
        if(!coversDeclarations(found,declared))return emptyList()
        if(published!=null){
            if(rule.kind==MediaKind.IMAGE&&published.explicitGallery&&
                !sameMembers(published.images,found))return emptyList()
            if(rule.kind==MediaKind.VIDEO&&published.videos.isNotEmpty()&&
                !sameMembers(published.videos,found))return emptyList()
        }
        return if (rule.kind in setOf(MediaKind.IMAGE,MediaKind.FILE)) found else found.singleOrNull()?.let(::listOf).orEmpty()
    }

    private fun fileLink(node:Element):String=node.attr("href").ifBlank{
        node.attr("data-download-url")}.ifBlank{node.attr("data-file-url")}

    private fun fileHints(node:Element,page:String):List<AdaptiveFileFormat>{
        val url=AdaptiveProviderUrl.resolve(page,fileLink(node))?:return emptyList()
        val named = listOfNotNull(AdaptiveFileFormat.fromUrl(url),
            AdaptiveFileFormat.fromName(node.attr("download").ifBlank{node.attr("data-filename")}))
        val declarations=AdaptiveFileFormat.declarations(named, node.attr("type"))
        // A generic ZIP may be a comic only when the owner selected the
        // comic module. Complete image-member validation follows transfer.
        // Never globally turn game/asset ZIP archives into comic books.
        return if(requestedArea=="COMICS"&&declarations.isEmpty()&&
            (URI(url).path.orEmpty().endsWith(".zip",true)||
                node.attr("download").endsWith(".zip",true)||
                node.attr("type").substringBefore(';').equals("application/zip",true)))
            listOf(AdaptiveFileFormat.CBZ) else declarations
    }

    private fun explicitFile(node:Element,page:String):AdaptiveCandidate?{
        val link=fileLink(node)
        val url=AdaptiveProviderUrl.resolve(page,link)?:return null
        val hints=fileHints(node,page)
        if(hints.size>1)return null
        val hint=hints.singleOrNull()
        val explicit=node.hasAttr("download")||node.attr("rel").split(Regex("\\s+")).contains("original")||
            node.hasAttr("data-download-url")||node.hasAttr("data-file-url")
        if(hint==null&&!explicit)return null
        if(hint==null&&(IMAGE.containsMatchIn(URI(url).path.orEmpty())||IMAGE.containsMatchIn(node.attr("download"))||
            VIDEO.containsMatchIn(URI(url).path.orEmpty())||ARCHIVE.containsMatchIn(URI(url).path.orEmpty())||
            node.attr("type").startsWith("image/")||node.attr("type").startsWith("video/")))return null
        return media(link,page,MediaKind.FILE)?.copy(fileFormat=hint)
    }

    private fun video(node: Element, link: String, page: String): AdaptiveCandidate? =
        media(link, page, MediaKind.VIDEO)?.takeIf {
            VIDEO.containsMatchIn(URI(it.url).path.orEmpty()) ||
                node.attr("type").substringBefore(';') in setOf("video/mp4", "video/webm", "video/quicktime")||
                requestedArea in setOf("VIDEOS","ADULT","HENTAI")&&
                    (node.hasAttr("download")||node.hasAttr("data-download-url")||
                        node.attr("rel").split(Regex("\\s+")).contains("original"))
        }

    // Only cache the selected declarations for this inspection, not page
    // scripts, response bytes or any authority to fetch the linked ids.
    private val observed=java.util.WeakHashMap<Document,AdaptiveStructuredMedia.Selection>()
    private fun structured(page:Document):AdaptiveStructuredMedia.Selection=observed.getOrPut(page){
        AdaptiveStructuredMedia.read(page.location(),
            page.select(STRUCTURED).asSequence().filterNot{it.hasAttr("src")||ignored(it)}
                .map{it.data()},MAX_ALBUM_ORIGINALS
        ){raw,kind->media(raw,page.location(),kind)}
    }

    private fun sameMembers(left:List<AdaptiveCandidate>,right:List<AdaptiveCandidate>):Boolean=
        left.size==right.size&&left.indices.all{mediaIdentity(left[it].url)==mediaIdentity(right[it].url)}

    private fun includesInOrder(actual:List<AdaptiveCandidate>,required:List<AdaptiveCandidate>):Boolean{
        var retained=0
        for(member in actual){
            if(retained==required.size)break
            if(mediaIdentity(member.url)==mediaIdentity(required[retained].url))retained++
        }
        return retained==required.size
    }

    // A remembered section may still work after an album gains a second
    // section. Never probe or issue just the surviving selector's subset.
    // Mixed markup needs exact ordered membership; homogeneous declarations
    // may also have separately eligible responsive originals between them.
    private fun coversDeclarations(actual:List<AdaptiveCandidate>,declared:HtmlPictures?):Boolean = when{
        declared==null || !declared.multiple->true
        !declared.complete->false
        declared.mixed->sameMembers(declared.members,actual)
        else->includesInOrder(actual,declared.members)
    }

    private data class HtmlPictures(
        val members:List<AdaptiveCandidate>,val mixed:Boolean,val complete:Boolean,val multiple:Boolean
    )
    private val htmlObserved=java.util.WeakHashMap<Document,HtmlPictures>()
    private fun htmlPictures(page:Document)=htmlObserved.getOrPut(page){readHtmlPictures(page)}
    private fun readHtmlPictures(page:Document):HtmlPictures{
        val members=linkedMapOf<String,AdaptiveCandidate>()
        val anchors=hashMapOf<Element,String>()
        val paired=hashSetOf<Element>()
        var owner:Element?=null
        var pictures=false
        var links=false
        var complete=true
        var oneOwner=true
        for(node in page.select(PICTURE_DECLARATIONS)){
            if(ignored(node))continue
            val container=node.closest("article,main")?:continue
            val anchor=node.normalName()=="a"
            val raw=if(anchor){
                if(!node.hasAttr("download")&&!node.attr("rel").split(SPACE).any{it.equals("original",true)})
                    continue
                val type=node.attr("type").substringBefore(';').trim().lowercase()
                val href=node.attr("href")
                val path=href.substringBefore('?').substringBefore('#')
                if(!type.startsWith("image/")&&!IMAGE.containsMatchIn(node.attr("download"))&&
                    !IMAGE.containsMatchIn(path)&&node.selectFirst(DECLARED_IMAGES)==null)continue
                links=true
                if(type.isNotBlank()&&!type.startsWith("image/")&&type!="application/octet-stream"||
                    VIDEO.containsMatchIn(path)||ARCHIVE.containsMatchIn(path))complete=false
                href
            }else{
                val field=ORIGINAL_ATTRIBUTES.firstOrNull{node.attr(it).isNotBlank()}
                if(field==null){complete=false;continue}
                pictures=true
                node.attr(field)
            }
            if(owner==null)owner=container else if(owner!==container)oneOwner=false
            val candidate=if('#' in raw)null else media(raw,page.location(),MediaKind.IMAGE)
            if(candidate==null){complete=false;continue}
            val identity=mediaIdentity(candidate.url)
            if(anchor)anchors[node]=candidate.url else {
                if(ORIGINAL_ATTRIBUTES.any{attr->
                    val other=node.attr(attr)
                    other.isNotBlank()&&other!=raw&&('#' in other||
                        media(other,page.location(),MediaKind.IMAGE)?.url!=candidate.url)
                })complete=false
                // A download wrapping its one matching full-size image is
                // one claim. Every other repeated slot is ambiguous, not
                // permission to silently remove a page from the album.
                val parent=node.closest("a")
                if(parent!=null&&parent in anchors){
                    if(anchors[parent]!=candidate.url||!paired.add(parent))complete=false
                    continue
                }
            }
            if(identity in members)complete=false else members[identity]=candidate
            if(members.size>MAX_ALBUM_ORIGINALS)return HtmlPictures(emptyList(),true,false,true)
        }
        return HtmlPictures(members.values.toList(),pictures&&links,complete&&oneOwner,members.size>1)
    }

    private fun explicitImage(node: Element, page: String): AdaptiveCandidate? {
        if (ignored(node)) return null
        val declared = node.attr("type").substringBefore(';').lowercase()
        val filename = node.attr("download")
        val candidate = media(node.attr("href"), page, MediaKind.IMAGE) ?: return null
        // An extensionless explicit original can still be an image if the
        // publisher supplies its MIME. Payload verification remains required.
        return candidate.takeIf {
            IMAGE.containsMatchIn(URI(it.url).path.orEmpty()) ||
                IMAGE.containsMatchIn(filename) || declared.startsWith("image/")
        }
    }

    private fun image(node: Element, page: String): AdaptiveCandidate? {
        if (ignored(node)) return null
        val link = node.closest("a[href]")
        val explicit = ORIGINAL_ATTRIBUTES.firstNotNullOfOrNull { attr ->
            media(node.attr(attr), page, MediaKind.IMAGE)
        } ?: link?.let {
            media(it.attr("href"), page, MediaKind.IMAGE)?.takeIf { original ->
                IMAGE.containsMatchIn(URI(original.url).path.orEmpty()) ||
                    it.hasAttr("download") || it.attr("rel") == "original"
            }
        }
        if (explicit != null) return explicit
        // A responsive set is eligible only inside selected content, with
        // multiple publisher sizes and a genuinely large advertised variant.
        if (node.closest("main,article,figure,[itemscope]") == null) return null
        val sources = node.parent()?.takeIf { it.normalName() == "picture" }
            ?.select("source[srcset]")?.toList().orEmpty() + node
        val variants = sources.flatMap { it.attr("srcset").split(',') }.mapNotNull {
            val match = WIDTH_VARIANT.matchEntire(it.trim()) ?: return@mapNotNull null
            val width = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            media(match.groupValues[1], page, MediaKind.IMAGE)?.copy(advertisedWidth = width, responsive = true)
        }
        if (variants.map { it.advertisedWidth }.distinct().size < 2) return null
        return variants.maxByOrNull { it.advertisedWidth ?: 0 }
            ?.takeIf { (it.advertisedWidth ?: 0) >= 1_200 }
    }

    private fun media(raw: String, page: String, kind: MediaKind): AdaptiveCandidate? {
        val url = AdaptiveProviderUrl.resolve(page, raw) ?: return null
        if (url == page || LOW_QUALITY.containsMatchIn(URI(url).path.orEmpty())) return null
        return AdaptiveCandidate(url, page, kind)
    }

    internal data class Continuation(val address:String?=null,val blocked:Boolean=false,val explicitEnd:Boolean=false)

    private data class PageProof(val counts:Set<Int>,val album:Continuation,val listing:Continuation)
    private val beforeRender=java.util.WeakHashMap<Document,PageProof>()
    private fun advertisedCounts(page:Document):Set<Int> = buildSet {
        SelectedAlbumScope.advertisedCount(title(page))?.let{add(it)}
        for(meta in page.select("meta[property=og:description],meta[name=description]")){
            if(!ignored(meta))SelectedAlbumScope.advertisedCount(meta.attr("content"))?.let{add(it)}
        }
    }

    private fun next(page:Document,catalog:Boolean):Continuation{
        val current=if(catalog)catalogueContinuation?.invoke(page)?:continuation(page,true,sameProvider)
            else continuation(page,false,sameProvider)
        val proof=beforeRender[page]?:return current
        val original=if(catalog)proof.listing else proof.album
        if(original.blocked||original.explicitEnd&&current.address!=null||
            original.address!=null&&(current.address==null||!sameCursor(original.address,current.address)))
            return Continuation(blocked=true)
        return current
    }

    private fun ignored(element: Element): Boolean = element.closest(EXCLUDED) != null
    private fun title(page: Document): String =
        page.selectFirst("main h1, article h1, h1")?.text().orEmpty().ifBlank { page.title() }
            .ifBlank { URI(page.location()).host.orEmpty() }.take(180)

    private class CandidateCountMismatch(message: String) : Exception(message)

    companion object {
        private const val MAX_DISCOVERY_CARDS = 160
        private const val EXPLICIT_LINKS = "a[download][href], a[rel~=original][href]"
        private const val FILE_LINKS = EXPLICIT_LINKS + ",main a[href],article a[href],main [data-download-url],article [data-file-url]"
        private const val MAX_CATALOG_SAMPLES = 8
        private const val MAX_ALBUM_PAGES = 20
        private const val MAX_ALBUM_ORIGINALS = 160
        private const val STRUCTURED = "script[type=application/ld+json]"
        private const val STRUCTURED_VIDEO = "@selected-video-jsonld"
        private const val MIXED_PICTURES = "@selected-image-members"
        private const val DECLARED_IMAGES = "img[data-full-src],img[data-full],img[data-highres],img[data-original],img[data-orig-file],img[data-zoom-image]"
        private const val PICTURE_DECLARATIONS = DECLARED_IMAGES + ",a[download],a[rel]"
        private const val EXCLUDED = "[hidden],nav,header,footer,aside,.related,.recommended,.recommendations,.preview,.trailer,.teaser,.ads,.advertisement,[data-ad],.carousel,.slider"
        private val CSS_TOKEN = Regex("[A-Za-z_][A-Za-z0-9_-]{0,60}")
        private val ORIGINAL_ATTRIBUTES = listOf("data-full-src", "data-full", "data-highres", "data-original", "data-orig-file", "data-zoom-image")
        private val WIDTH_VARIANT = Regex("""(\S+)\s+(\d{2,5})w""")
        private val IMAGE = Regex("""(?i)\.(?:png|jpe?g|gif|webp|avif)$""")
        private val ARCHIVE = Regex("""(?i)\.(?:zip|rar|7z)$""")
        private val VIDEO = Regex("""(?i)\.(?:mp4|webm|mov|m4v)$""")
        private val LOW_QUALITY = Regex("""(?i)(?:^|[/_.-])(?:thumb(?:nails?)?|preview|poster|teaser|trailer|preroll|avatar|logo|banner|placeholder|ads?)(?=[/_.-]|$)""")
        private val PAGE_PATH = Regex("""/(?:(?:page|paged|p)/)\d+$""", RegexOption.IGNORE_CASE)
        private val WORDPRESS_PAGE=Regex("query-[0-9]+-page")
        private val ORDINAL_KEYS=setOf("page","paged","p","pagenum","page_num")
        private val PAGE_PARAMETERS = ORDINAL_KEYS + setOf("offset","cursor","start",
            "after","before","next","next_cursor","page_cursor","page_token","pagetoken",
            "continuation","continuationtoken","continuation_token","startafter","start_after")
        private val SPACE=Regex("""\s+""")
        private val NEXT_LABELS=setOf("next","next page","go to next page","more results","load more",
            "older posts","older entries","suivant","suivante","page suivante","次へ","次のページ","次のページへ",
            "次頁","다음","다음 페이지","下一页","下一頁")
        private val PAGER_SCOPES=listOf(".pagination",".pager",".wp-pagenavi",".page-links",".pagination-links",
            ".wp-block-query-pagination","nav[aria-label*=pagination]","[data-pagination]")
        private val PAGERS=PAGER_SCOPES.joinToString(",")
        private fun inPager(vararg selectors:String)=PAGER_SCOPES.flatMap{scope->
            selectors.map{selector->"$scope $selector"}
        }.joinToString(",")
        private val PAGER_LINKS=inPager("a[href]")+",a.page-numbers[href]"
        private val PAGER_MARKERS=inPager("[aria-current=page]",".active",".current")
        private fun nextLabel(value:String):Boolean {
            if(value.length !in 1..96)return false
            val label=value.trim{it.isWhitespace()||it in "›»→⟩❯▶>"}
            return label.lowercase() in NEXT_LABELS
        }
        private fun selectionPath(uri:URI)=uri.rawPath.orEmpty().trimEnd('/').replace(PAGE_PATH,"")
        internal fun continuation(page:Document,catalog:Boolean,
                              sameProvider:(String)->Boolean,native:Boolean=false,
                              sibling:(String,String)->Boolean=::paginationSibling,
                              orderOf:(String)->Int?=::pageOrdinal):Continuation{
            val current=page.location()
            val accepted=linkedSetOf<String>()
            val advertised=linkedSetOf<String>()
            val selectedOrdinals=page.select(PAGER_MARKERS).asSequence().filterNot{
                it.closest("[hidden],aside,.related,.recommended,.recommendations,.ads,.advertisement,[data-ad],.carousel,.slider")!=null
            }.mapNotNull{it.text().trim().toIntOrNull()}.toSet()
            val ordinal=orderOf(current)?:selectedOrdinals.singleOrNull()?:1
            var unsupported=selectedOrdinals.any{it!=ordinal}
            var hasMore=false
            var explicitEnd=false
            // A plain link (including a nested text span) or JS-only load
            // button is common on adaptive sites. Do not equate the absence
            // of rel=next or a .pagination wrapper with complete coverage.
            val controls=page.select("a,link[rel],button,[data-next-url],[data-next-page],[data-load-more],"+
                "[data-has-more],[data-next-cursor],[data-infinite-scroll],"+
                ".load-more,.load-more-pages,.load-more-chapters,[role=button],[data-next]")
            for(control in controls){
                val marker=control.attr("data-has-more").trim().lowercase()
                val more=marker=="true"||marker=="1"||control.attr("data-next-cursor").isNotBlank()||
                    control.hasAttr("data-next")&&control.attr("data-next").lowercase() !in setOf("false","0")||
                    control.hasAttr("data-infinite-scroll")&&control.attr("data-infinite-scroll").lowercase() !in setOf("false","0")||
                    control.hasAttr("data-load-more")&&control.attr("data-load-more").lowercase() !in setOf("false","0")||
                    control.hasClass("load-more")||control.hasClass("load-more-pages")||
                    control.hasClass("load-more-chapters")
                val rel=control.hasAttr("rel")&&control.attr("rel").split(SPACE).any{it.equals("next",true)}
                // Icon-only pagers often put "Next" on the containing li,
                // or expose it only as a tooltip. Use that as evidence of
                // direction, never as a template for constructing a URL.
                val actionable=control.normalName()=="a"||control.normalName()=="button"||
                    control.attr("role").equals("button",true)
                val explicit=rel || control.hasClass("next") || nextLabel(control.attr("aria-label")) ||
                    control.hasAttr("data-next-url") || control.hasAttr("data-next-page") ||
                    actionable&&(
                        more&&control.hasAttr("href")||
                        control.closest(".pagination-next,.wp-pag__next,.wp-block-query-pagination-next")!=null||
                        control.hasClass("nextpostslink")&&control.closest(".wp-pagenavi")!=null||
                        control.parent()?.hasClass("next")==true&&control.closest(PAGERS)!=null||
                        nextLabel(control.attr("title"))&&
                            (control.closest(PAGERS)!=null||control.text().none{it.isLetterOrDigit()})||
                        nextLabel(control.text()))
                val stopped=marker=="false"||marker=="0"
                if(!more&&!explicit&&!stopped)continue
                if(control.closest("[hidden],aside,.related,.recommended,.recommendations,.ads,.advertisement,[data-ad],.carousel,.slider")!=null)continue
                val disabled=control.hasAttr("disabled")||control.attr("aria-disabled").equals("true",true)||
                    control.hasClass("disabled")||control.closest("[aria-disabled=true],.disabled")!=null
                if((stopped&&!more&&!control.hasAttr("href")&&!control.hasAttr("data-next-url")&&
                    !control.hasAttr("data-next-page")||explicit&&disabled)&&
                    (rel||control.closest(PAGERS)!=null))
                    explicitEnd=true
                if(!more&&!explicit||disabled)continue
                if(!rel&&stopped&&!more&&!control.hasAttr("href")&&!control.hasAttr("data-next-url")&&
                    !control.hasAttr("data-next-page"))continue
                if(more)hasMore=true
                if(!explicit)continue
                // Load-more controls often expose a URL in data-next-page
                // rather than href. A lone number is not a request template.
                // When several attributes exist, require them to agree.
                val hint=control.attr("data-next-page").trim()
                val numbered=hint.isNotEmpty()&&hint.all{it in '0'..'9'}
                val href=control.attr("href").trim().takeUnless{it=="#"}
                if(!href.isNullOrEmpty()&&control.normalName()!="a"&&control.normalName()!="link"){
                    unsupported=true
                    continue
                }
                val declarations=listOf(href,
                    control.attr("data-next-url").trim(),hint.takeUnless{numbered})
                    .filterNotNull().filter{it.isNotBlank()}
                val targets=declarations.map{raw->if('#' in raw)null else AdaptiveProviderUrl.resolve(current,raw)}
                val url=targets.distinct().singleOrNull()
                if(url==null||!sameProvider(url)||
                    numbered&&(hint.toIntOrNull()==null||hint.toIntOrNull()!=orderOf(url))){
                    unsupported=true
                    continue
                }
                if(sameCursor(current,url))throw AdapterException("Publisher pagination repeats the current page")
                if(sibling(current,url)){
                    // Compare *all* publisher-declared siblings before
                    // filtering gaps. Two conflicting next links are not
                    // made consistent by discarding one as out of sequence.
                    advertised+=url
                    if(advertised.size>1)throw AdapterException("Publisher exposes conflicting continuation cursors")
                    val to=orderOf(url)?.toLong()
                    if(to!=null&&to!=ordinal+1L)unsupported=true else accepted+=url
                }
                // A next-album link is navigation, never an instruction to merge
                // unrelated albums. Same-path unknown cursors are not exhaustion.
                else if(catalog || selectionPath(URI(current))==selectionPath(URI(url)))unsupported=true
            }
            if(!unsupported){
                // Numbered controls alone are meaningful only when the exact
                // successor exists. Also compare a separately advertised
                // Next with the numbered successor; one cannot mask the other.
                var later=false
                val scoped=page.select(PAGER_LINKS)
                // Never reparse the pager selector for every unrelated
                // anchor on native listings with thousands of cards.
                val discover=native&&accepted.isEmpty()
                val markers:Set<Element> = if(discover)scoped.toHashSet() else emptySet()
                val numbered=if(discover)page.select("a[href]") else scoped
                for(control in numbered){
                    if(control.hasAttr("disabled")||control.attr("aria-disabled").equals("true",true)||
                        control.hasClass("disabled")||control.closest("[hidden],[aria-disabled=true],.disabled,"+
                            "aside,.related,.recommended,.recommendations,.ads,.advertisement,[data-ad],.carousel,.slider")!=null)continue
                    val raw=control.attr("href")
                    val url=if('#' in raw)null else AdaptiveProviderUrl.resolve(current,raw)
                    val paging=url!=null&&sameProvider(url)&&sibling(current,url)
                    if(discover&&!paging&&control !in markers)continue
                    if(!paging&&url!=null&&orderOf(url)==null&&
                        selectionPath(URI(current))!=selectionPath(URI(url)))continue
                    val label=control.text().trim().replace(",","").toIntOrNull()
                    val number=label?:if(paging)orderOf(requireNotNull(url)) else null
                    if(number==null)continue
                    if(number<=ordinal)continue
                    later=true
                    if(number.toLong()!=ordinal+1L)continue
                    if(paging&&url!=null&&(orderOf(url)==number||orderOf(url)==null&&url in accepted))
                        accepted+=url
                    else unsupported=true
                }
                if(later&&accepted.isEmpty())unsupported=true
            }
            if(accepted.size>1)throw AdapterException("Publisher exposes conflicting continuation cursors")
            return if(unsupported || hasMore&&accepted.isEmpty())Continuation(blocked=true)
                else Continuation(accepted.singleOrNull(),explicitEnd=accepted.isEmpty()&&explicitEnd)
        }

        private fun pageOrdinal(address:String):Int?{
            val uri=URI(address)
            PAGE_PATH.find(uri.rawPath.orEmpty().trimEnd('/'))?.let{return it.value.substringAfterLast('/').toIntOrNull()}
            return uri.rawQuery.orEmpty().split('&').singleOrNull{
                val name=it.substringBefore('=').lowercase()
                name in ORDINAL_KEYS||WORDPRESS_PAGE.matches(name)
            }?.substringAfter('=',"")?.toIntOrNull()
        }

        internal fun paginationSibling(current:String,candidate:String):Boolean{
            val a=URI(current)
            val b=URI(candidate)
            if(!AdaptiveProviderUrl.samePublisher(current,candidate)||sameCursor(current,candidate) ||
                selectionPath(a)!=selectionPath(b))return false
            fun parameters(uri:URI)=uri.rawQuery.orEmpty().split('&').filter{it.isNotBlank()}
            fun key(pair:String)=pair.substringBefore('=').lowercase()
            fun cursor(pair:String)=key(pair) in PAGE_PARAMETERS||WORDPRESS_PAGE.matches(key(pair))
            // A repeated identity key is ordered. Swapping its values can
            // select another feed, even when every key/value pair is present.
            fun identity(uri:URI)=parameters(uri).filterNot(::cursor)
            if(identity(a)!=identity(b))return false
            val cursors=parameters(b).filter(::cursor)
            if(cursors.any{it.substringAfter('=',"").isBlank()} ||
                cursors.distinctBy{key(it)}.size!=cursors.size)return false
            // Ambiguous ordinals cannot become "opaque" merely because
            // singleOrNull failed. WordPress Query Loop IDs select different
            // lists even when their page numbers are consecutive.
            val pathNumber=PAGE_PATH.find(b.rawPath.orEmpty().trimEnd('/'))
            val numbered=cursors.filter{key(it) in ORDINAL_KEYS||WORDPRESS_PAGE.matches(key(it))}
            if(numbered.size>1||pathNumber!=null&&numbered.isNotEmpty())return false
            val number=pathNumber?.value?.substringAfterLast('/')?:numbered.singleOrNull()?.substringAfter('=')
            if(number!=null&&number.all{it in '0'..'9'}&&number.toIntOrNull()==null)return false
            val previousBlock=parameters(a).map(::key).filter{WORDPRESS_PAGE.matches(it)}
            if(previousBlock.isNotEmpty()&&previousBlock!=numbered.map(::key))return false
            return pathNumber!=null || cursors.isNotEmpty()
        }

        internal fun sameCursor(left:String,right:String):Boolean=AdaptiveProviderUrl.sameSelection(left,right)
        private fun mediaFile(url: String): Boolean = URI(url).path.orEmpty().let {
            IMAGE.containsMatchIn(it) || VIDEO.containsMatchIn(it) || ARCHIVE.containsMatchIn(it) ||
                AdaptiveFileFormat.fromName(it)!=null
        }
        fun mediaIdentity(url: String): String {
            val uri = URI(url)
            val query = uri.rawQuery.orEmpty().split('&').filter {
                val name = it.substringBefore('=').lowercase()
                name.isNotEmpty() && !name.startsWith("x-amz-")
            }
            val path = url.substringBefore('?')
            return if (query.isEmpty()) path else "$path?${query.joinToString("&")}"
        }
    }
}
