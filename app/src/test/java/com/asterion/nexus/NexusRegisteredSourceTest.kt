package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusRegisteredSourceTest {
    private val sha="a".repeat(64)
    @Test fun registeredRevisionUsesExactLocationAndExtent(){
        val pin=NexusRegisteredSource.pin("collection",17,sha,240,"x.cbz","application/vnd.comicbook+zip","downloader/x")
        assertEquals("registry-location:17",pin.getString("assetId"))
        assertEquals(NexusCorpusProtocol.digest("registry-location:17:"+sha+":240:"),pin.getString("sourceRevision"))
        assertEquals(pin.getString("sourceRevision"),pin.getString("assetRevision"))
        assertEquals("downloader/x",pin.getString("sourceKind"))
        assertTrue(pin.isNull("providerMd5"))
        val group=pin.getJSONArray("sourceGroups").getJSONObject(0)
        assertEquals("registry-all",group.getString("kind"))
        assertEquals("collection",group.getString("collectionId"))
        assertEquals(pin.getString("assetId"),group.getString("sourceIdentity"))
        assertNotEquals(pin.getString("sourceRevision"),NexusRegisteredSource.revision(18,sha,240))
    }
    @Test fun inventoryProjectionPreservesRegisteredIdentityWithoutNewVerification(){
        val rev=NexusRegisteredSource.revision(17,sha,240)
        val pin=NexusRegisteredSource.inventoryPin("registry","registry-location:17",17,"17:"+sha,240,rev,
            "x.cbz","application/vnd.comicbook+zip","downloader/x",1234,true)
        assertEquals(sha,pin.getString("originalSha256"))
        assertEquals("registry",pin.getString("collectionId"))
        assertEquals("downloader/x",pin.getString("sourceKind"))
        assertEquals(rev,pin.getString("sourceRevision"))
        assertEquals(rev,pin.getString("assetRevision"))
        assertEquals("not-verified-by-this-inventory",pin.getString("verificationStatus"))
        assertEquals("captured-with-inventory",pin.getString("donorKindStatus"))
        assertEquals(1234L,pin.getLong("registeredVerifiedAtEpochMs"))
        assertTrue(pin.isNull("modified"))
        assertTrue(pin.isNull("providerMd5"))
        val legacy=NexusRegisteredSource.inventoryPin("registry","registry-location:17",17,"17:"+sha,240,rev,
            "x.cbz","application/vnd.comicbook+zip","downloader/x",1234,false)
        assertEquals("resolved-current-location",legacy.getString("donorKindStatus"))
    }
    @Test(expected=NexusCorpusProtocol.Denied::class) fun inventoryPinRejectsDifferentLocationInPath(){
        NexusRegisteredSource.inventoryHash("registry-location:17",17,"18:"+sha,240,
            NexusRegisteredSource.revision(17,sha,240))
    }
    @Test(expected=NexusCorpusProtocol.Denied::class) fun inventoryPinRejectsDifferentExtent(){
        NexusRegisteredSource.inventoryHash("registry-location:17",17,"17:"+sha,241,
            NexusRegisteredSource.revision(17,sha,240))
    }
    @Test fun oldLiveTokensKeepTheirOriginalShaPin(){
        val pin=NexusRegisteredSource.pin("collection",17,sha,240,"x","text/plain","import",true)
        assertTrue(pin.isNull("sourceRevision"))
        assertEquals(sha,pin.getString("originalSha256"))
        NexusRegisteredSource.checkToken(JSONObject().put("location",17).put("sha",sha),17,sha,240)
    }
    @Test(expected=NexusCorpusProtocol.Denied::class) fun newTokenRejectsChangedExtent(){
        val token=JSONObject().put("location",17).put("sha",sha)
            .put("sourceRevision",NexusRegisteredSource.revision(17,sha,240))
        NexusRegisteredSource.checkToken(token,17,sha,241)
    }
    @Test(expected=NexusCorpusProtocol.Denied::class) fun cannotMasqueradeAsCloudProof(){
        NexusRegisteredSource.pin("collection",17,sha,240,"x","text/plain","cloud-verified")
    }
}
