package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadSharedResourceTest {
    private val hash="a".repeat(64)
    private fun metadata()=JSONObject().put("resourceIdentity","publisher:neutral-material").put("version","2")
        .put("requiredRelativePath",false)
    private fun member(metadata:JSONObject)=NexusDownloadV11Contract.Member("cloth","https://source.example/cloth.png","cloth.png",bytes=2048,sha256=hash,metadata=metadata.toString())
    private fun work(m:NexusDownloadV11Contract.Member)=NexusDownloadV11Contract.Work("work","source","3D Assets","Neutral asset","asset","edition",listOf(m),true)
    private fun receipt(metadata:JSONObject)=NexusDownloadV11Store.Published(listOf("prior"),
        NexusDownloadV11Contract.Receipt("owner","/assets/cloth.png",1,2048,hash,"c".repeat(32)),JSONObject().put("verifiedResource",metadata).toString())
    private fun resource()=JSONObject().put("identity","publisher:neutral-material").put("version","2").put("requiredRelativePath",false).put("sha256",hash).put("bytes",2048)
    @Test fun crossSiteReorderingDoesNotRedownloadExactCompatibleResource(){
        val first=metadata().put("compatibility",JSONObject("""{"engine":{"texture":true,"version":2},"formats":["png","raw"]}"""))
        val next=metadata().put("compatibility",JSONObject("""{"formats":["png","raw"],"engine":{"version":2,"texture":true}}"""))
        val m=member(next);val w=work(m)
        assertEquals(NexusDownloadV11SharedResource.proof(work(member(first)),member(first)),NexusDownloadV11SharedResource.proof(w,m))
        val prior=receipt(resource().put("compatibility",first.getJSONObject("compatibility")))
        assertEquals(prior.receipt,NexusDownloadV11SharedResource.attach(w,m,prior).receipt)
        val wrong=receipt(resource().put("compatibility",JSONObject("""{"engine":{"texture":true,"version":2},"formats":["raw","png"]}""")))
        assertThrows(IllegalArgumentException::class.java){NexusDownloadV11SharedResource.attach(w,m,wrong)}
    }
    @Test fun malformedOrUnverifiedResourceNeverBecomesSharedIdentity(){
        for(bad in listOf(JSONObject.NULL,"unknown",1)){
            val m=member(metadata().put("compatibility",bad))
            assertNull(NexusDownloadV11SharedResource.proof(work(m),m))
        }
        val m=member(metadata());val w=work(m)
        assertThrows(IllegalArgumentException::class.java){NexusDownloadV11SharedResource.attach(w,m,receipt(resource().put("compatibility","unknown")))}
        assertThrows(IllegalArgumentException::class.java){NexusDownloadV11SharedResource.attach(w,m,receipt(resource().put("sha256","b".repeat(64))))}
        assertThrows(IllegalArgumentException::class.java){NexusDownloadV11SharedResource.attach(w,m,receipt(resource().put("bytes",2049)))}
        assertNotNull(NexusDownloadV11SharedResource.attach(w,m,receipt(resource())))
    }
}
