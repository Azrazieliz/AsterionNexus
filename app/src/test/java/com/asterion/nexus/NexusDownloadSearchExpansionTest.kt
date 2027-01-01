package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadSearchExpansionTest {
    @Test fun alternateRetrievalDoesNotChangeCreatorIdentity(){
        val term="marmaladestar"
        val variants=NexusDownloadSearchRelevance.mediaProbeVariants(term,"Artworks")
        assertTrue(variants.any{it.retrieval=="\"marmaladestar\""})
        assertTrue(variants.any{it.retrieval.contains("illustrator artwork")})
        assertTrue(variants.all{it.qualification==term})
        val unrelated=JSONObject().put("creator","Illustrator")
        assertFalse(NexusDownloadSearchRelevance.qualifiedWork(variants.last().qualification,"Artwork",unrelated,emptyList()))
        val actual=JSONObject().put("creator","Marmalade☆Star")
        assertTrue(NexusDownloadSearchRelevance.qualifiedWork(variants.last().qualification,"庭",actual,emptyList()))
        assertTrue(NexusDownloadSearchRelevance.mediaProbeVariants("https://publisher.invalid/private","Artworks").isEmpty())
        assertTrue(NexusDownloadSearchRelevance.normalizedVariants("https://publisher.invalid/private?token=secret").isEmpty())
    }
    @Test fun localeQualifiedPublisherIdentityIsExactNotAQuotedWork(){
        val selected=JSONObject().put("site","Pixiv").put("artistId","42").put("postId","77")
        val unrelated=JSONObject().put("site","Pixiv").put("artistId","43").put("postId","78")
        assertTrue(NexusDownloadSearchRelevance.providerSelection("https://www.pixiv.net/en/users/42",selected))
        assertTrue(NexusDownloadSearchRelevance.providerSelection("https://pixiv.net/zh-cn/artworks/77",selected))
        assertTrue(NexusDownloadSearchRelevance.publisherBoundWork("creatoralias","creatoralias","https://www.pixiv.net/ja/users/42","庭",selected,emptyList()))
        assertFalse(NexusDownloadSearchRelevance.publisherBoundWork("creatoralias","creatoralias","https://www.pixiv.net/ja/users/42","Unrelated",unrelated,emptyList()))
        assertFalse(NexusDownloadSearchRelevance.providerSelection("https://pixiv.net/en/users/42/following",selected))
        assertFalse(NexusDownloadSearchRelevance.providerSelection("https://user@pixiv.net/en/users/42",selected))
    }
}
