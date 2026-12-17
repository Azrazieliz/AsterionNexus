package com.azrael.galleryflow

import android.content.Context
import com.azrael.pixivdumpsync.RegistrationMedia
import org.json.JSONObject
import java.security.MessageDigest

internal class AdaptiveGalleryAdapter(private val context: Context) : SourceAdapter {
    override val source = SourceId.ADAPTIVE
    override val enabled = true
    override val statusLabel = "Provider discovery and original verification"

    override fun matches(url: String): Boolean = AdaptiveProviderUrl.parse(url) != null
    override fun resolveEntity(inputUrl: String): SourceEntity = catalog(inputUrl).entity

    internal data class IndexedCatalog(
        val entity: SourceEntity,
        val entries: List<AdaptiveCard>,
        val next: String?,
        val kind: MediaKind,
        val version: Long,
        val samples: Int,
        val fileArea: String? = null,
        val routes:Map<String,AdaptiveRecipe>,
        val verifiedRoutes:Set<String> = emptySet(),
        val repairPrevious:AdaptiveRecipeHistory.Snapshot?=null,
        val repairChanged:Boolean=false,
        val continuationBlocked:Boolean=false,
        val explicitEnd:Boolean=false
    )

    fun catalog(
        seed: String,
        page: String? = null,
        requestedArea:String?=null,
        progress: (String) -> Unit = {}
    ): IndexedCatalog = catalogInternal(seed,page,{!Thread.currentThread().isInterrupted},progress,requestedArea)

    fun catalogAuthorized(seed:String,page:String,requestedArea:String,checkpoint:()->Boolean):IndexedCatalog=
        catalogInternal(seed,page,checkpoint,{},requestedArea)

    fun repairCatalog(seed:String,requestedArea:String,progress:(String)->Unit={},
                      checkpoint:()->Boolean={!Thread.currentThread().isInterrupted}):IndexedCatalog=
        catalogInternal(seed,null,checkpoint,progress,requestedArea,forceRepair=true)

    fun catalogPending(seed:String,requestedArea:String,checkpoint:()->Boolean,
                       progress:(String)->Unit={}):IndexedCatalog=
        catalogInternal(seed,null,checkpoint,progress,requestedArea)

    private fun catalogInternal(
        seed: String,
        page: String?,
        checkpoint: () -> Boolean,
        progress: (String) -> Unit,
        requestedArea:String?=null,
        forceRepair:Boolean=false
    ): IndexedCatalog {
        // New enrollment supplies a normalized seed. Existing registrations
        // retain their exact durable key, even if URL normalization differs.
        val canonical = seed.takeIf{AdaptiveProviderUrl.parse(it)!=null}
            ?: throw AdapterException("Enter a public HTTPS provider URL")
        if(!GalleryListing.retainable(canonical)||page?.let(GalleryListing::retainable)==false)
            throw AdapterException(PRIVATE_SELECTION)
        if(page!=null&&!AdaptiveProviderUrl.samePublisher(canonical,page))
            throw AdapterException("Provider pagination left its registered origin")
        val id = entityId(canonical)
        val snapshot = AdaptiveRecipeHistory.read(context, id)
        val registered=com.azrael.pixivdumpsync.SourceIndexDb(context).use{db->
            db.exactSource(canonical)?.takeIf{it.adapter=="adaptive"}?.area
        }
        val area=requestedArea?:registered?:if(RegistrationMedia.pictureOnlyPublisher(canonical)) "ARTWORK" else null
        check(listOfNotNull(registered,area).all{RegistrationMedia.mayUseModule(canonical,it)}){
            RegistrationMedia.PICTURE_WEBSITE
        }
        val engine=engine(canonical,checkpoint,area)
        progress(if (snapshot == null) "Discovering publisher structure" else "Checking saved provider procedure")
        val address = page ?: canonical
        val result = engine.catalog(address, if(forceRepair)emptyList() else snapshot.candidates(), progress,
            continuation=address!=canonical).let(::retainedCatalog)
        if(address!=canonical)checkNotNull(snapshot){"Verify the provider's first page before pagination"}
        // Forced repair learns with no saved procedures. The engine now
        // verifies every representative complete selection before returning
        // a newly learned recipe. Re-probing only the first entry here
        // would duplicate work and could exhaust the inspection budget.
        if(forceRepair)check(result.samples>0&&result.entries.isNotEmpty()){
            "Learned procedure did not reproduce representative selections"
        }
        if(!checkpoint())throw SyncCancelledException()
        val stored=AdaptiveRecipeHistory.verifiedCatalog(context,id,canonical,snapshot,
            result.recipe,result.verifiedRoutes.map{result.routes.getValue(it)},result.samples,requireExpected=forceRepair)
        val entity = SourceEntity(source, id, result.title, canonical, "site")
        return IndexedCatalog(entity,result.entries,result.next,result.recipe.kind,stored.revision,
            result.samples,result.recipe.fileArea,result.routes,result.verifiedRoutes,
            snapshot.takeIf{forceRepair},forceRepair&&stored.revision!=snapshot?.revision,result.continuationBlocked,
            result.explicitEnd&&!result.continuationBlocked)
    }

    override fun enumerateGalleries(entity: SourceEntity): Sequence<GalleryRef> = sequence {
        val visited = linkedSetOf<String>()
        val emitted = linkedSetOf<String>()
        val memberships=hashSetOf<String>()
        var page: String? = entity.canonicalUrl
        while (page != null) {
            if (!SyncControl.checkpoint()) throw SyncCancelledException()
            if (!visited.add(page) || visited.size > MAX_PAGES)
                throw AdapterException("Catalog pagination could not be completed")
            val catalog = catalogInternal(entity.canonicalUrl, page, SyncControl::checkpoint, {})
            if(!memberships.add(GalleryListing.membership(catalog.entries.asSequence().map{it.url}))&&!catalog.explicitEnd)
                throw AdapterException("Provider pagination repeated an earlier page")
            for (entry in catalog.entries) {
                if (emitted.add(entry.url))
                    yield(GalleryRef(source, KyoraSelectedGalleryIdentity.galleryId(source, entry.url),
                        entity.stableId, entry.url, entry.title))
            }
            if(catalog.continuationBlocked)throw AdapterException("Provider continuation unsupported; coverage incomplete")
            page = catalog.next
        }
    }

    override fun fetchGallery(gallery: GalleryRef): Pair<GalleryMeta, List<MediaRef>> {
        val snapshot = AdaptiveRecipeHistory.read(context, gallery.entityStableId)
            ?: throw AdapterException("Provider discovery has not been verified")
        val (registration,admitted,pinned)=com.azrael.pixivdumpsync.SourceIndexDb(context).use{db->
            val registered=db.exactSource(snapshot.seed)?.takeIf{it.adapter=="adaptive"}
                ?:throw AdapterException("Provider module is not registered")
            Triple(registered,db.admittedAdaptiveItems(snapshot.seed,listOf(gallery.canonicalUrl)).singleOrNull(),
                db.adaptiveSelectionRecipe(registered,gallery.canonicalUrl))
        }
        val area=registration.area
        check(RegistrationMedia.catalogueRecipe(registration)){RegistrationMedia.PICTURE_WEBSITE}
        if(admitted!=null)check(admitted.area==area){"Original does not belong to this provider module"}
        check(AdaptiveProviderUrl.sameProvider(snapshot.seed,gallery.canonicalUrl)){"Selection left the registered provider"}
        val engine=engine(snapshot.seed,SyncControl::checkpoint,area)
        // A provisional kind never grants authority or vetoes another
        // original kind in the explicitly selected module. Prefer exact
        // retained evidence, then the corroborated provider recipe bank.
        val imagePublisher=RegistrationMedia.pictureOnlyPublisher(snapshot.seed)||
            RegistrationMedia.pictureOnlyPublisher(gallery.canonicalUrl)
        val eligible=(listOfNotNull(pinned)+snapshot.candidates()).distinct().filter{
            (!imagePublisher||it.kind!=MediaKind.VIDEO)&&
                com.azrael.pixivdumpsync.AdaptiveProviderRouting.accepts(area,it.kind,it.fileArea)
        }
        check(eligible.isNotEmpty()){"No saved extraction procedure for the selected content module"}
        val album = engine.album(snapshot.seed, gallery.canonicalUrl,eligible)
        check((!imagePublisher||album.recipe.kind!=MediaKind.VIDEO)&&
            com.azrael.pixivdumpsync.AdaptiveProviderRouting.accepts(area,album.recipe.kind,album.recipe.fileArea)){
            "Selected original is outside the registered module"
        }
        if(!SyncControl.checkpoint())throw SyncCancelledException()
        com.azrael.pixivdumpsync.SourceIndexDb(context).use{db->
            check(db.reconcileAdaptiveSelection(registration,gallery.canonicalUrl,album.recipe)){
                "Provider registration changed during original verification; retry with the retained selection"
            }
        }
        val publicationHost = requireNotNull(AdaptiveProviderUrl.parse(snapshot.seed)).host.removePrefix("www.")
        if (album.promoteRecipe && album.recipe != snapshot.current) {
            val current = AdaptiveRecipeHistory.verified(context, gallery.entityStableId,
                snapshot.seed, snapshot, album.recipe, if (album.recipe.listingSelector == null) 1 else 2)
            SyncControl.updateMessage("Verified updated provider procedure v${current.revision}")
        }
        val meta = GalleryMeta(source, gallery.stableId, gallery.entityStableId,
            gallery.canonicalUrl, album.title, emptyList(), gallery.publishedAt, album.pages)
        val media = album.originals.mapIndexed { index, original ->
            val candidate = original.candidate
            val identity = AdaptiveProviderEngine.mediaIdentity(candidate.url)
            val derivedIdentity=if(candidate.fileFormat==AdaptiveFileFormat.PDF&&area in setOf("BOOKS","COMICS"))
                identity+"|pdf-edition-v1|"+area else identity
            MediaRef(source, digest(gallery.stableId + "|" + derivedIdentity), gallery.stableId,
                index, candidate.url, identity, candidate.page, original.mime, candidate.kind,
                provider = publicationHost, expectedOriginalWidth = original.width,
                expectedOriginalHeight=original.height,expectedOriginalBytes=original.expectedBytes,
                publicationArea=area,observedTag=original.observedTag)
        }
        return meta to if(area=="COMICS"&&album.recipe.kind==MediaKind.IMAGE)
            listOf(GalleryIllustratedSelection.compose(meta,media)) else media
    }

    private fun engine(seed:String,checkpoint:()->Boolean,area:String?)=AdaptiveProviderEngine(
        AdaptiveProbePass(AdaptiveProviderTransport(context,seed,checkpoint),checkpoint),area
    ) { AdaptiveProviderUrl.sameProvider(seed, it) }

    companion object {
        internal const val PRIVATE_SELECTION="Temporary item link · use Add a link for this item instead"
        /** Never persist a signed card URL to SourceIndex or GalleryHistory.
         * A page with gaps is not exhausted; its authorized cursor remains
         * repairable. Filtering must not promote an unsampled card. */
        internal fun retainedCatalog(catalog:AdaptiveCatalog):AdaptiveCatalog{
            val entries=catalog.entries.filter{GalleryListing.retainable(it.url)}.map{card->
                card.copy(preview=card.preview?.takeIf(GalleryListing::retainable))
            }
            val verified=entries.mapNotNull{it.url.takeIf(catalog.verifiedRoutes::contains)}.toSet()
            if(verified.isEmpty())throw AdapterException(PRIVATE_SELECTION)
            val blocked=catalog.continuationBlocked||entries.size!=catalog.entries.size||
                catalog.next?.let(GalleryListing::retainable)==false
            val primary=catalog.routes.getValue(verified.first())
            return catalog.copy(entries=entries,recipe=primary,verifiedRoutes=verified,samples=verified.size,
                routes=entries.associate{it.url to if(it.url in verified)catalog.routes.getValue(it.url) else primary},
                continuationBlocked=blocked,next=catalog.next.takeUnless{blocked})
        }
        private const val MAX_PAGES = 80
        fun entityId(seed: String): String = "discovered:" + digest(seed)
        private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    }
}

/**
 * All gallery and catalog operations run in Nexus's main process. Replacing
 * the current recipe and its rollback copy is a single synchronous write.
 * A slower concurrent inspection cannot overwrite a newer verified repair.
 */
internal object AdaptiveRecipeHistory {
    private const val FILE = "nexus_verified_provider_recipes_v1"

    data class Snapshot(
        val seed: String,
        val revision: Long,
        val current: AdaptiveRecipe,
        val previous: AdaptiveRecipe?,
        val samples: Int,
        val alternatives:List<AdaptiveRecipe> = emptyList()
    )

    @Synchronized fun read(context: Context, id: String): Snapshot? {
        val raw = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(id, null)
            ?: return null
        val value = JSONObject(raw)
        val alternatives=value.optJSONArray("alternatives")
        return Snapshot(value.getString("seed"),value.getLong("revision"),
            decode(value.getJSONObject("current")),value.optJSONObject("previous")?.let(::decode),
            value.getInt("samples"),if(alternatives==null)emptyList() else
                (0 until alternatives.length()).map{decode(alternatives.getJSONObject(it))})
    }

    @Synchronized fun verified(
        context: Context,
        id: String,
        seed: String,
        expected: Snapshot?,
        recipe: AdaptiveRecipe,
        samples: Int
    ): Snapshot = verifiedCatalog(context,id,seed,expected,recipe,listOf(recipe),samples)

    @Synchronized fun verifiedCatalog(
        context:Context,id:String,seed:String,expected:Snapshot?,
        recipe:AdaptiveRecipe,observed:List<AdaptiveRecipe>,samples:Int,
        requireExpected:Boolean=false
    ):Snapshot{
        val latest=read(context,id)
        if(requireExpected&&latest?.revision!=expected?.revision)
            throw AdapterException("A newer provider procedure was installed; reopen the website and retry")
        // The returned recipe revision must describe this inspection,
        // never the unrelated procedure a concurrent worker committed.
        // A matching newer bank can be reused; otherwise let the original
        // caller retry against the actual newest revision.
        if(latest!=null&&latest.revision!=expected?.revision){
            if(recipe in latest.candidates()&&observed.all{it in latest.candidates()})return latest
            throw AdapterException("Provider procedure changed during verification; retry with the retained revision")
        }
        val previous=if(latest?.current==recipe)latest?.previous else latest?.current
        // Bound rollback history per family, not globally: a later audio
        // page must not evict the only working book or asset procedure.
        val bank=(listOf(recipe)+observed+latest.candidates()).distinct()
            .groupBy{it.kind to it.fileArea}.values.flatMap{it.take(8)}
        val alternatives=bank.filter{it!=recipe&&it!=previous}
        if(latest!=null&&latest.current==recipe&&latest.previous==previous&&
            latest.alternatives==alternatives)return latest
        val value=Snapshot(seed,(latest?.revision?:0)+1,recipe,previous,samples,alternatives)
        save(context,id,value)
        return value
    }

    /** If registration did not commit, restore only the precise recipe
     * revision written by this repair; never overwrite another worker's
     * verified update. Keep revisions monotonic when restoring a prior recipe. */
    @Synchronized fun rollbackRepair(context:Context,id:String,installed:Long,prior:Snapshot?):Boolean{
        val latest=read(context,id)?:return false
        if(latest.revision!=installed)return false
        if(prior==null){
            check(context.getSharedPreferences(FILE,Context.MODE_PRIVATE).edit().remove(id).commit()){
                "Unadopted provider procedure could not be removed"
            }
        }else save(context,id,prior.copy(revision=latest.revision+1))
        return true
    }

    private fun save(context:Context,id:String,value:Snapshot){
        val encoded=JSONObject().put("seed",value.seed).put("revision",value.revision)
            .put("current",encode(value.current)).put("samples",value.samples)
        value.previous?.let{encoded.put("previous",encode(it))}
        encoded.put("alternatives",org.json.JSONArray().apply{value.alternatives.forEach{put(encode(it))}})
        check(context.getSharedPreferences(FILE,Context.MODE_PRIVATE).edit()
            .putString(id, encoded.toString()).commit()) { "Verified provider procedure could not be saved" }
    }

    internal fun encode(recipe: AdaptiveRecipe): JSONObject = JSONObject()
        .put("listing", recipe.listingSelector.orEmpty())
        .put("original", recipe.originalSelector).put("kind", recipe.kind.name)
        .put("fileArea",recipe.fileArea.orEmpty())

    internal fun decode(value: JSONObject): AdaptiveRecipe = AdaptiveRecipe(
        value.getString("listing").takeIf(String::isNotBlank),
        value.getString("original"), MediaKind.valueOf(value.getString("kind")),
        value.optString("fileArea").takeIf{it.isNotBlank()}
    )
}

private fun AdaptiveRecipeHistory.Snapshot?.candidates(): List<AdaptiveRecipe> =
    (listOfNotNull(this?.current,this?.previous)+this?.alternatives.orEmpty()).distinct()
