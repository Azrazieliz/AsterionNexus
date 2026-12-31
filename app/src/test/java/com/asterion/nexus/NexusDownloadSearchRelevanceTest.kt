package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import org.json.JSONArray

class NexusDownloadSearchRelevanceTest {
    @Test fun observedCreatorAliasesAndJapaneseTitlesAreNotSubstringNoise(){
        val query="marmaladestar"
        assertTrue(NexusDownloadSearchRelevance.publisher(query,"マーマレード★スター | Marmalade☆Star",null,
            "https://blog.livedoor.jp/marmaladestar")>0)
        assertTrue(NexusDownloadSearchRelevance.work(query,"異世界の庭",
            listOf("マーマレード★スター","Ｍａｒｍａｌａｄｅ Star"),"https://fiction.example/work/17")>0)
        assertEquals(0,NexusDownloadSearchRelevance.publisher(query,"Industrial compressor replacement",null,
            "https://parts.example/air-compressors"))
        assertEquals(0,NexusDownloadSearchRelevance.work("marmalade","Not Marmalades",
            emptyList(),"https://fiction.example/work/17"))
        assertTrue(NexusDownloadSearchRelevance.work("マーマレード","マーマレード★スター",
            emptyList(),"https://fiction.example/work/17")>0)
    }
    @Test fun aliasesAndDecodedPathsRemainEvidenceWithoutLiteralEnglishTitles(){
        assertTrue(NexusDownloadSearchRelevance.publisher("a snow fox","暁の狐",null,
            "https://fiction.example/creator/a%20snow%20fox")>0)
        assertEquals(0,NexusDownloadSearchRelevance.publisher("snowfox","Compressor","Spare parts",
            "https://snowfox.example/parts"))
        assertTrue(NexusDownloadSearchRelevance.correspondence("Aurora Atlas",listOf("Aurora Atlas"))>
            NexusDownloadSearchRelevance.correspondence("Aurora Atlas",listOf("The latest Aurora Atlas release")))
    }
    @Test fun onlyAnObservedMatchingIdentityCanOpenAnotherQueryVariant(){
        val observed=listOf(listOf("マーマレード★スター","Marmalade☆Star","Marmalade Star"),
            listOf("Different Creator","異なる作者"))
        assertEquals(setOf("マーマレード★スター","Marmalade☆Star","Marmalade Star"),
            NexusDownloadSearchRelevance.qualifiedAliasVariants("marmaladestar",observed).toSet())
        assertTrue(NexusDownloadSearchRelevance.qualifiedAliasVariants("landscape illustration",observed).isEmpty())
        assertTrue("auroraatlas" in NexusDownloadSearchRelevance.normalizedVariants("Aurora Atlas"))
    }

    @Test fun incidentalWorkLocatorCannotQualifyButVerifiedAliasesCan(){
        val irrelevant=JSONObject().put("workUrl","https://synthetic.example/quartz").put("creator","Other")
            .put("provenance",JSONObject().put("query","Quartz"))
        val actual=JSONObject().put("workUrl","https://synthetic.example/work/5")
            .put("searchIdentityAliases",JSONArray().put(JSONArray().put("クォーツ").put("Quartz")))
        assertFalse(NexusDownloadSearchRelevance.qualifiedWork("Quartz","Compressor",irrelevant,emptyList()))
        assertTrue(NexusDownloadSearchRelevance.qualifiedWork("Quartz","庭",actual,emptyList()))
        assertTrue(NexusDownloadSearchRelevance.qualifiedWork("https://synthetic.example/quartz","Compressor",irrelevant,emptyList()))
    }
    @Test fun matchedProfileHitDoesNotAuthorizeUnrelatedQuotedWork(){
        val artist=JSONObject().put("site","Pixiv").put("artistId","42").put("postId","77")
        val unrelated=JSONObject().put("site","Pixiv").put("artistId","43").put("postId","78")
        val profile="https://www.pixiv.net/users/42"
        assertTrue(NexusDownloadSearchRelevance.publisherBoundWork("Quartz","Quartz creator",profile,"庭",artist,emptyList()))
        assertFalse(NexusDownloadSearchRelevance.publisherBoundWork("Quartz","Quartz creator",profile,"Unrelated",unrelated,emptyList()))
        assertFalse(NexusDownloadSearchRelevance.publisherBoundWork("Quartz","Another creator",profile,"庭",artist,emptyList()))
    }
    @Test fun typedCreatorProfileHandleResolvesDifferentScriptWithoutGrantingTransportIdentity(){
        val work="https://publisher.invalid/marmaladestar/entries/123"
        val profile="https://publisher.invalid/marmaladestar/"
        assertEquals("marmaladestar",NexusDownloadSearchRelevance.creatorProfileHandle(work,profile))
        assertNull(NexusDownloadSearchRelevance.creatorProfileHandle(work,work))
        assertNull(NexusDownloadSearchRelevance.creatorProfileHandle(work,"https://cdn.invalid/marmaladestar"))
        assertNull(NexusDownloadSearchRelevance.creatorProfileHandle(work,"https://publisher.invalid/author"))
        val row=org.json.JSONObject().put("workUrl",work).put("creator","マーマレード★スター")
        assertFalse(NexusDownloadSearchRelevance.qualifiedWork("marmaladestar","Illustration",row,emptyList()))
        row.put("searchIdentityAliases",org.json.JSONArray().put(org.json.JSONArray(listOf("マーマレード★スター","marmaladestar"))))
        assertTrue(NexusDownloadSearchRelevance.qualifiedWork("marmaladestar","Illustration",row,emptyList()))
    }


    @Test fun pixivSelectedPostAuthorNameIsPositiveRelevanceNotInferredFromId() {
        val raw=JSONObject().put("userId","1234").put("userName","星の作家")
        val name=checkNotNull(com.azrael.pixivdumpsync.PixivApi.artworkArtistName(raw))
        val row=JSONObject().put("artistId",raw.getString("userId")).put("artistName",name)
        assertTrue(NexusDownloadSearchRelevance.qualifiedWork("星の作家","A mountain",row,emptyList()))
        assertFalse(NexusDownloadSearchRelevance.qualifiedWork("別の作家","A mountain",row,emptyList()))
        assertNull(com.azrael.pixivdumpsync.PixivApi.artworkArtistName(JSONObject().put("userId","1234")))
        assertNull(com.azrael.pixivdumpsync.PixivApi.artworkArtistName(JSONObject().put("userName",1234)))
    }

    @Test fun artistHistoryDoesNotRepeatRejectedOrCyclicCursorForever(){
        val recovery=NexusDownloadV11Artworks
        assertEquals(NexusDownloadV11Artworks.ArtistCursorAction.RESTART_AUTHENTICATED,recovery.artistCursorRecovery(true,true,false))
        assertEquals(NexusDownloadV11Artworks.ArtistCursorAction.INDEPENDENT_PUBLIC,recovery.artistCursorRecovery(true,true,true))
        assertEquals(NexusDownloadV11Artworks.ArtistCursorAction.INDEPENDENT_PUBLIC,recovery.artistCursorRecovery(true,false,false))
        assertEquals(NexusDownloadV11Artworks.ArtistCursorAction.DEFER,recovery.artistCursorRecovery(false,false,false))
    }
}
