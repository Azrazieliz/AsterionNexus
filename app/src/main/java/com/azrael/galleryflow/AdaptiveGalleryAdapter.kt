package com.azrael.galleryflow

import android.content.Context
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
        val fileArea: String? = null
    )

    fun catalog(
        seed: String,
        page: String? = null,
        progress: (String) -> Unit = {}
    ): IndexedCatalog = catalogInternal(seed, page, { !Thread.currentThread().isInterrupted }, progress)

    private fun catalogInternal(
        seed: String,
        page: String?,
        checkpoint: () -> Boolean,
        progress: (String) -> Unit
    ): IndexedCatalog {
        val canonical = AdaptiveProviderUrl.parse(seed)?.toString()
            ?: throw AdapterException("Enter a public HTTPS provider URL")
        val id = entityId(canonical)
        val snapshot = AdaptiveRecipeHistory.read(context, id)
        val engine = engine(canonical, checkpoint)
        progress(if (snapshot == null) "Discovering publisher structure" else "Checking saved provider procedure")
        val address = page ?: canonical
        val result = engine.catalog(address, snapshot.candidates(), progress)
        val stored = if (address == canonical)
            AdaptiveRecipeHistory.verified(context, id, canonical, snapshot, result.recipe, result.samples)
        else checkNotNull(snapshot) { "Verify the provider's first page before pagination" }
        val entity = SourceEntity(source, id, result.title, canonical, "site")
        return IndexedCatalog(entity, result.entries, result.next, result.recipe.kind, stored.revision, result.samples,result.recipe.fileArea)
    }

    override fun enumerateGalleries(entity: SourceEntity): Sequence<GalleryRef> = sequence {
        val visited = linkedSetOf<String>()
        val emitted = linkedSetOf<String>()
        var page: String? = entity.canonicalUrl
        while (page != null) {
            if (!SyncControl.checkpoint()) throw SyncCancelledException()
            if (!visited.add(page) || visited.size > MAX_PAGES)
                throw AdapterException("Catalog pagination could not be completed")
            val catalog = catalogInternal(entity.canonicalUrl, page, SyncControl::checkpoint, {})
            for (entry in catalog.entries) {
                if (emitted.add(entry.url))
                    yield(GalleryRef(source, KyoraSelectedGalleryIdentity.galleryId(source, entry.url),
                        entity.stableId, entry.url, entry.title))
            }
            page = catalog.next
        }
    }

    override fun fetchGallery(gallery: GalleryRef): Pair<GalleryMeta, List<MediaRef>> {
        val snapshot = AdaptiveRecipeHistory.read(context, gallery.entityStableId)
            ?: throw AdapterException("Provider discovery has not been verified")
        val engine = engine(snapshot.seed, SyncControl::checkpoint)
        val album = engine.album(snapshot.seed, gallery.canonicalUrl, snapshot.candidates())
        val publicationHost = requireNotNull(AdaptiveProviderUrl.parse(snapshot.seed)).host.removePrefix("www.")
        if (album.recipe != snapshot.current) {
            val current = AdaptiveRecipeHistory.verified(context, gallery.entityStableId,
                snapshot.seed, snapshot, album.recipe, if (album.recipe.listingSelector == null) 1 else 2)
            SyncControl.updateMessage("Verified updated provider procedure v${current.revision}")
        }
        val meta = GalleryMeta(source, gallery.stableId, gallery.entityStableId,
            gallery.canonicalUrl, album.title, emptyList(), gallery.publishedAt, album.pages)
        val media = album.originals.mapIndexed { index, original ->
            val candidate = original.candidate
            val identity = AdaptiveProviderEngine.mediaIdentity(candidate.url)
            MediaRef(source, digest(gallery.stableId + "|" + identity), gallery.stableId,
                index, candidate.url, identity, candidate.page, original.mime, candidate.kind,
                provider = publicationHost, expectedOriginalWidth = original.width,
                expectedOriginalHeight = original.height, expectedOriginalBytes = original.expectedBytes)
        }
        return meta to media
    }

    private fun engine(seed: String, checkpoint: () -> Boolean) = AdaptiveProviderEngine(
        AdaptiveProviderTransport(context, seed, checkpoint)
    ) { AdaptiveProviderUrl.sameProvider(seed, it) }

    companion object {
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
        val samples: Int
    )

    @Synchronized fun read(context: Context, id: String): Snapshot? {
        val raw = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(id, null)
            ?: return null
        val value = JSONObject(raw)
        return Snapshot(value.getString("seed"), value.getLong("revision"),
            decode(value.getJSONObject("current")), value.optJSONObject("previous")?.let(::decode),
            value.getInt("samples"))
    }

    @Synchronized fun verified(
        context: Context,
        id: String,
        seed: String,
        expected: Snapshot?,
        recipe: AdaptiveRecipe,
        samples: Int
    ): Snapshot {
        val latest = read(context, id)
        if (latest != null && (latest.revision != expected?.revision || latest.current == recipe))
            return latest
        val value = Snapshot(seed, (latest?.revision ?: 0) + 1, recipe, latest?.current, samples)
        val encoded = JSONObject().put("seed", seed).put("revision", value.revision)
            .put("current", encode(recipe)).put("samples", samples)
        value.previous?.let { encoded.put("previous", encode(it)) }
        check(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(id, encoded.toString()).commit()) { "Verified provider procedure could not be saved" }
        return value
    }

    private fun encode(recipe: AdaptiveRecipe): JSONObject = JSONObject()
        .put("listing", recipe.listingSelector.orEmpty())
        .put("original", recipe.originalSelector).put("kind", recipe.kind.name)
        .put("fileArea",recipe.fileArea.orEmpty())

    private fun decode(value: JSONObject): AdaptiveRecipe = AdaptiveRecipe(
        value.getString("listing").takeIf(String::isNotBlank),
        value.getString("original"), MediaKind.valueOf(value.getString("kind")),
        value.optString("fileArea").takeIf{it.isNotBlank()}
    )
}

private fun AdaptiveRecipeHistory.Snapshot?.candidates(): List<AdaptiveRecipe> =
    listOfNotNull(this?.current, this?.previous).distinct()
