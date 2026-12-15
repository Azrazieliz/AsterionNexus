package com.asterion.nexus

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider

/** A snapshot of one registered location. A disconnected cloud proof must
 * never fall through to a same-name or same-hash copy on another account. */
internal data class NexusBookChoice(
    val location: Long, val sha: String, val title: String, val mime: String,
    val length: Long, val kind: String, val account: String,
    val remote: NexusCloudOperations.Remote?
) {
    fun matches(item: NexusRegistry.Item) = item.locationId == location && item.sha256 == sha &&
        item.displayName == title && item.mime == mime && item.length == length &&
        item.sourceKind == kind && item.accountKey == account

    /** Reopen on the caller's IO worker, immediately before applying an effect.
     * Fresh provider metadata must agree with the *whole* verified proof. */
    fun requireCurrent(ctx: Context, format: String): Uri {
        require(accepts(format, mime))
        val registry = NexusRegistry(ctx)
        val item = registry.findLocation(location, sha) ?: error("Book was removed")
        check(matches(item)) { "Selected book changed" }
        if (remote == null) {
            check(kind != "cloud-verified" && registry.localPresent(item) && registry.verifyOriginal(item)) {
                "The selected device copy is unavailable or has changed"
            }
            return NexusLibraryProvider.uriForItem(ctx, item)
        }
        val currentScope = scope(ctx)
        check(currentScope == remote.account && remote.md5.matches(digest32)) { "Reconnect the selected TeraBox account" }
        val uri = FgTeraboxDocumentsProvider.uriForAccount(remote.account, remote.path, remote.bytes)
        val live = NexusCloudIdentity.selected(ctx, uri)
        check(live == remote && NexusCloudIdentity.knownForSelected(ctx, uri, live, false) == sha &&
            snapshot(registry, item, currentScope) == this && scope(ctx) == currentScope) {
            "Cloud book changed. Select and verify the correct edition again."
        }
        return uri
    }

    data class Row(val item: NexusRegistry.Item, val choice: NexusBookChoice?)
    data class Page(val rows: List<Row>, val newer: Boolean, val older: Boolean, val connected: Boolean)

    companion object {
        private val digest32 = Regex("[0-9a-f]{32}")

        fun encode(item: NexusBookChoice): String = JSONObject().apply {
            put("location", item.location); put("sha", item.sha); put("title", item.title)
            put("kind", item.kind); put("account", item.account); put("length", item.length); put("mime", item.mime)
            item.remote?.let { remote ->
                put("scoped", JSONObject().put("account", remote.account).put("id", remote.fsId)
                    .put("path", remote.path).put("md5", remote.md5).put("bytes", remote.bytes))
            }
        }.toString()

        fun decode(record: String): NexusBookChoice {
            val row = JSONObject(record)
            val remote = if (!row.has("scoped")) null else row.getJSONObject("scoped").let {
                NexusCloudOperations.Remote(it.getString("account"), it.getLong("id"), it.getString("path"),
                    it.getLong("bytes"), it.getString("md5"))
            }
            return NexusBookChoice(row.getLong("location"), row.getString("sha"), row.getString("title"),
                row.getString("mime"), row.getLong("length"), row.getString("kind"), row.getString("account"), remote)
                .also {
                    require(it.location > 0L && it.length > 0L && it.sha.matches(Regex("[a-f0-9]{64}")))
                    require(it.kind != "cloud-verified" || (remote != null && remote.account == it.account))
                    if (remote != null) require(remote.bytes == it.length && remote.md5.matches(Regex("[a-f0-9]{32}")))
                }
        }

        fun accepts(format: String, mime: String) = when (format) {
            "EPUB" -> mime == "application/epub+zip"
            "ZIP" -> mime in setOf("application/vnd.comicbook+zip", "application/x-cbz", "application/zip")
            else -> false
        }

        /** A unique connected reader account suffices for read-only matching.
         * This does not invent or alter the upload destination. */
        fun scope(ctx: Context): String = NexusCloudPublication.publicationScope(ctx).ifBlank {
            FgTeraboxClient.accounts(ctx).singleOrNull()?.scope.orEmpty()
        }

        fun snapshot(registry: NexusRegistry, item: NexusRegistry.Item, scope: String): NexusBookChoice? {
            val cloud = item.sourceKind == "cloud-verified"
            val remote = if (!cloud && registry.localPresent(item)) null else {
                if (scope.isBlank()) return null
                val proof = (if (cloud) registry.exactVerifiedCloudLocation(item) else registry.evictedLocation(item))
                    ?: return null
                if (proof.account != scope || proof.length != item.length || proof.sha256 != item.sha256 ||
                    !proof.md5.matches(digest32) || !registry.hasVerifiedCloudLocation(proof)) return null
                NexusCloudOperations.Remote(proof.account, proof.fsId, proof.path, proof.length, proof.md5)
            }
            return NexusBookChoice(item.locationId, item.sha256, item.displayName, item.mime, item.length,
                item.sourceKind, item.accountKey, remote)
        }

        fun page(ctx: Context, format: String, query: String, boundary: Long, newer: Boolean, requiredSha: String? = null): Page {
            val registry = NexusRegistry(ctx)
            val account = scope(ctx)
            val matches = registry.bookSelectionPage(query, format, boundary, newer, 25, account, requiredSha)
            val page = matches.take(24).let { if (newer) it.asReversed() else it }
            return Page(page.map { Row(it, snapshot(registry, it, account)) },
                if (newer) matches.size > 24 else boundary != 0L,
                if (newer) boundary != 0L else matches.size > 24, account.isNotEmpty())
        }
    }
}
