package com.asterion.videoflow

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class SharedDirectVideoPlanTest{
    private val address="https://media.example.org/approved.mp4?v=one&page=2"
    private val browser="11111111-1111-4111-8111-111111111111"
    private val upload="22222222-2222-4222-8222-222222222222"
    private val plan=SharedDirectVideoPlan(address,browser,upload,"/Videos",719,"a".repeat(64))

    @Test fun exactPublicSearchAndPasteAreTheSamePlanNotTheSameProposedUuid(){
        assertTrue(SharedDirectVideoPlan.compatible(address,null,null,anonymous=true,video=true))
        assertTrue(SharedDirectVideoPlan.compatible(address,address,"approved.mp4",anonymous=true,video=true))
        val one=DirectSubmission(UUID.randomUUID(),address,upload,plan)
        val two=DirectSubmission(UUID.randomUUID(),address,upload,plan)
        assertNotEquals(one.root,two.root)
        assertNotEquals(one.encode(),two.encode())
        assertEquals(one,DirectSubmission.decode(one.root,one.encode()))
        assertEquals(one.shared?.key(),DirectSubmission.decode(two.root,two.encode()).shared?.key())
        assertFalse(runCatching{DirectSubmission.decode(two.root,one.encode())}.isSuccess)
    }

    @Test fun noQueryCanonicalizationOrAccountFolderEgressAliases(){
        val different=listOf(plan.copy(url=address.replace("v=one","v=two")),
            plan.copy(url=address.replace("v=one&page=2","page=2&v=one")),
            plan.copy(upload=browser),plan.copy(browser=upload),plan.copy(path="/Other"),
            plan.copy(folder=720),plan.copy(egress="b".repeat(64)))
        assertEquals(different.size+1,(listOf(plan)+different).map{it.key()}.toSet().size)
        assertEquals(plan,SharedDirectVideoPlan.decode(plan.encode()))
        assertEquals(address,SharedDirectVideoPlan.decode(plan.encode()).url)
    }

    @Test fun ordinaryAuthReferrerAudioAndFilenameRemainOutsideTheSharedLane(){
        fun allowed(url:String=address,ref:String?=null,filename:String?=null,
                    anonymous:Boolean=true,video:Boolean=true)=
            SharedDirectVideoPlan.compatible(url,ref,filename,anonymous,video)
        assertFalse(allowed(anonymous=false))
        assertFalse(allowed(video=false))
        assertFalse(allowed(ref="https://publisher.example.org/watch/20"))
        assertFalse(allowed(filename="another.mp4"))
        assertFalse(allowed(url=address+"&token=opaque"))
        assertFalse(allowed(url=address+"#t=15"))
        assertFalse(allowed(url="https://media.example.org/watch/20"))
        assertFalse(allowed(url="https://media.example.org/approved.m3u8"))
        assertFalse(runCatching{SharedDirectVideoPlan.decode(plan.encode().replace("public-anonymous","session"))}.isSuccess)
        assertFalse(runCatching{SharedDirectVideoPlan.decode(plan.encode().replace("video-mp4","audio-mp4"))}.isSuccess)
    }

    @Test fun priorSealedAndPlainDirectReceiptsRemainUnassignedToSharedCustody(){
        val earlier=DirectSubmission(UUID.randomUUID(),address,upload)
        assertEquals(earlier,DirectSubmission.decode(earlier.root,earlier.encode()))
        assertNull(DirectSubmission.decode(earlier.root,address).shared)
        assertNull(DirectSubmission.decode(earlier.root,address).destination)
    }
}
