package com.azrael.galleryflow

import com.azrael.pixivdumpsync.ProviderRetirement
import com.azrael.pixivdumpsync.SiteControls
import com.azrael.pixivdumpsync.SourceIndexParser
import java.net.URI

/** No permission, reference media, provider session or sync state is portable.
 * Reconstruct the identity from the same native source rules as Add website;
 * never substitute a publisher landing for an unrecognised narrower path. */
internal object LegacyRegistration {
    fun accepted(source: String, id: String, title: String, address: String, kind: String): SourceEntity? {
        if (address.length !in 1..8192 || id.length !in 1..512 || title.length > 512 ||
            title.any { it.isISOControl() } || id.any { it.isISOControl() }) return null
        val type = SourceId.entries.firstOrNull { it.wireName == source } ?: return null
        if (!AdapterRegistry.available(type) || ProviderRetirement.isRetired(address) ||
            !SourceIndexParser.safe(address)) return null
        val parsed = AdaptiveProviderUrl.parse(address) ?: return null
        if (parsed.queryParameterNames.any { it.lowercase() in setOf("key", "token", "auth", "password", "access_token",
                "session", "sessionid", "cookie", "signature", "sig", "x-amz-signature") }) return null
        val uri = URI(address)
        if (uri.rawFragment != null || uri.rawUserInfo != null) return null
        val name = title.ifBlank { uri.host }
        val expected = try {
            if (type == SourceId.ADAPTIVE)
                SourceEntity(type, AdaptiveGalleryAdapter.entityId(address), name, address, "site")
            else {
                val adapter = AdapterRegistry.forUrl(address)
                if (adapter.source != type || !adapter.enabled) return null
                when (adapter) {
                    is GenericSiteAdapter -> adapter.savedIdentity(address, name, kind)
                    is KiutakuAdapter -> adapter.savedIdentity(address)
                    // These native implementations derive ids from just the URL.
                    is BuonDuaAdapter, is FourKhdAdapter, is CosplayTeleAdapter, is EveriaAdapter ->
                        adapter.resolveEntity(address)
                    else -> return null
                }
            }
        } catch (_: Exception) { return null }
        return expected.takeIf { it.stableId == id && it.kind == kind &&
            SiteControls.sameRegistration(it.canonicalUrl, address) }?.copy(displayName = name)
    }
}
