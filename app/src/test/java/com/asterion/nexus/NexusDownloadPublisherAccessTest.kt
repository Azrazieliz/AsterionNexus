package com.asterion.nexus

import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Test
import org.junit.Assert.*
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Work

class NexusDownloadPublisherAccessTest {
    private fun selected(raw:String)=listOf(JSONObject(raw))
    @Test fun selectedExplicitPaidWorkAndPositivePurchaseOnlyAreNotAcquireable(){
        val explicit=NexusDownloadPublisherAccess.assess(selected("""{"name":"Selected title","isAccessibleForFree":false}"""),null,true)
        assertTrue(explicit.blocksAcquisition)
        val offer=NexusDownloadPublisherAccess.assess(selected("""{"name":"Selected title","offers":{"price":"8.50"}}"""),null,false)
        assertEquals(NexusDownloadPublisherAccess.State.PAID_ONLY,offer.state)
        val mixed=NexusDownloadPublisherAccess.assess(selected("""{"offers":[{"price":"0"},{"price":"8"}]}"""),null,false)
        assertFalse(mixed.blocksAcquisition)
    }
    @Test fun selectedFreeOriginalDoesNotInheritAnUnrelatedPriceOrAdWall(){
        val html=Jsoup.parse("""<main><article><h1>Free landscape</h1></article>
          <aside data-paywall="true"><meta itemprop="isAccessibleForFree" content="false"/>Subscribe</aside></main>""")
        val free=NexusDownloadPublisherAccess.assess(selected("""{"isAccessibleForFree":true,"offers":{"price":"25"}}"""),html,true)
        assertEquals(NexusDownloadPublisherAccess.State.FREE,free.state)
        val unknown=NexusDownloadPublisherAccess.assess(emptyList(),html,false)
        assertEquals(NexusDownloadPublisherAccess.State.UNSPECIFIED,unknown.state)
        val gate=Jsoup.parse("""<main data-access="purchase-required"><h1>Selected title</h1></main>""")
        assertTrue(NexusDownloadPublisherAccess.assess(emptyList(),gate,false).blocksAcquisition)
    }
    private fun w(title:String,members:List<Member>,meta:String="{}",complete:Boolean=true)=Work(
        "work","source","Custom",title,"source:work","original",members,complete,meta)
    private fun m(id:String,file:String,mime:String)=Member(id,"https://media.example/$file",file,mime)
    @Test fun structureNotKeywordsDeterminesCompatibleMediaShape(){
        assertEquals("Audio",NexusDownloadObservedCatalogue.classify(w("pictures and geometry",listOf(m("a","recording.wav","audio/wav"))))?.compatibleModule)
        val source=w("soundtrack",listOf(m("a","model.glb","model/gltf-binary"),m("b","texture.png","image/png")))
        assertEquals("3D Assets",NexusDownloadObservedCatalogue.classify(source)?.compatibleModule)
        assertEquals("model-and-dependencies",NexusDownloadObservedCatalogue.classify(source)?.family)
        assertNull(NexusDownloadObservedCatalogue.classify(source.copy(completeInventory=false)))
        assertNull(NexusDownloadObservedCatalogue.classify(w("Model",listOf(m("a","preview.png","image/png")),
            """{"publisherSelectedTypes":["3DModel"]}"""))?.compatibleModule)
        assertNull(NexusDownloadObservedCatalogue.classify(w("Video",listOf(m("a","clip.mp4","video/mp4"))))?.compatibleModule)
    }
}
