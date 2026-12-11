package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusResearchWebAuthorityTest {
    private fun provider()=JSONObject().put("id","wiki").put("api","https://example.org/api.php")
        .put("researchAuthorized",true).put("researchRightsReference","owner-research-right")
        .put("lineageGroup","independent-source").put("expiresAtEpochMs",20000L)
        .put("imageOrigins",JSONArray().put("https://images.example.org"))
    private fun opening(p:JSONObject=provider())=JSONObject().put("maximumCacheBytes",1048576L).put("maximumReadWork",1000000L)
        .put("chunkBytes",4096).put("maximumTextWindowScalars",2048).put("maximumApiBytes",8192)
        .put("timeoutMs",5000).put("userAgent","Nexus authorized research").put("providers",JSONArray().put(p))
    private fun validate(o:JSONObject)=NexusResearchWebAuthority.validate(o,1048576L,10000L)
    @Test fun webOnlyGrantHasNoLocalCorpusOrFallback(){
        val pin="a".repeat(64)
        val raw=JSONObject("""{
          "trust":{"trustedKeys":{"owner":["$pin"]}},"namespace":"owner","revision":"$pin",
          "research":{"executionAuthorized":true,"researchGrant":true,"hostIssuer":"owner",
            "networkScope":"selected","linguisticProvider":{},"taxonomy":{},
            "maximumStateBytes":4096,"maximumJournalBytes":8192,"maximumActions":5,"maximumSources":2,
            "maximumHits":8,"maximumWindows":10,"maximumCandidates":7,"maximumOriginalBytes":1048576},
          "sources":[],"hostPublicKey":"$pin","pageSize":4,"maximumReceiptBytes":8192,
          "maximumMetadataBytes":16777216
        }""")
        fun read()=NexusNativeResearch.parse(raw.toString())
        val policy=raw.getJSONObject("research")
        assertTrue(runCatching{read()}.isFailure)
        val web=provider().put("expiresAtEpochMs",System.currentTimeMillis()+600000L)
        policy.put("webOriginalCapture",opening(web))
        assertTrue(read().sources.isEmpty())
        assertFalse(read().research.has("nexusOriginalCapture"))
        policy.put("nexusOriginalCapture",JSONObject().put("maximumCacheBytes",1048576)
            .put("maximumReadWork",1000000).put("chunkBytes",4096).put("maximumTextWindowScalars",2048))
        assertTrue(runCatching{read()}.isFailure)
        policy.remove("nexusOriginalCapture")
        web.put("researchAuthorized",false)
        assertTrue(runCatching{read()}.isFailure)
    }
    @Test fun exactPublicResearchRightsAndOriginsAreAdmitted(){
        validate(opening())
        assertTrue(runCatching{validate(opening(provider().put("constructionAuthorized",true)))}.isFailure)
        validate(opening(provider().put("constructionAuthorized",true).put("constructionRightsReference","separate-right")))
    }
    @Test fun noHostPathInjectionOrUnapprovedEndpoint(){
        assertTrue(runCatching{validate(opening().put("cacheDirectory","/sdcard"))}.isFailure)
        assertTrue(runCatching{validate(opening(provider().put("api","http://example.org/api.php")))}.isFailure)
        assertTrue(runCatching{validate(opening(provider().put("api","https://user@example.org/api.php")))}.isFailure)
        assertTrue(runCatching{validate(opening(provider().put("imageOrigins",JSONArray().put("https://images.example.org/path"))))}.isFailure)
        assertTrue(runCatching{validate(opening(provider().put("expiresAtEpochMs",9999L)))}.isFailure)
        assertTrue(runCatching{validate(opening(provider().put("researchAuthorized",false)))}.isFailure)
    }
    @Test fun pinnedOriginalRequiresDigestLineageAndNoCanonicalTruthClaim(){
        val hash="a".repeat(64)
        val p=provider().put("kind","pinned-https")
        p.remove("imageOrigins")
        val pin=JSONObject().put("contract","asterion.web-original/1").put("sourceKind","HTTPS-PINNED")
            .put("providerId","wiki").put("api",p.getString("api")).put("assetId","file").put("assetRevision","v1")
            .put("locator","https://example.org/original.png").put("remoteSha256",hash)
            .put("mime","image/png").put("originalBytes",1024).put("metadata",JSONObject().put("title","Original"))
            .put("sourceGroups",JSONArray().put("independent-source").put("content-sha256:$hash")).put("claimsCanonicalTruth",false)
        p.put("documents",JSONArray().put(pin));validate(opening(p))
        pin.put("claimsCanonicalTruth",true)
        assertTrue(runCatching{validate(opening(p))}.isFailure)
        pin.put("claimsCanonicalTruth",false).put("sourceGroups",JSONArray().put("independent-source"))
        assertTrue(runCatching{validate(opening(p))}.isFailure)
    }
}
