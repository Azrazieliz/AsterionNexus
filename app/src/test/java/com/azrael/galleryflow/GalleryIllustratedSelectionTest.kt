package com.azrael.galleryflow

import org.junit.Assert.*
import org.junit.Test

class GalleryIllustratedSelectionTest {
    private val url="https://publisher.example/comic"
    private val gallery=GalleryMeta(SourceId.ADAPTIVE,"g","e",url,"Comic",emptyList(),null,listOf(url))
    private fun page(id:String)=MediaRef(SourceId.ADAPTIVE,id,"g",0,url+"/"+id,url+"/"+id,url,
        "image/png",MediaKind.IMAGE,expectedOriginalWidth=100,expectedOriginalHeight=200,
        expectedOriginalBytes=1000L,publicationArea="COMICS")
    @Test fun orderedOriginalsAreOneStableZipPublication(){
        val pages=listOf(page("one"),page("two"))
        val selected=GalleryIllustratedSelection.compose(gallery,pages)
        assertEquals(MediaKind.FILE,selected.kind)
        assertEquals("application/vnd.comicbook+zip",selected.mimeHint)
        assertEquals("COMICS",selected.publicationArea)
        assertEquals(url,selected.url)
        assertEquals(pages,selected.illustratedPages)
        assertEquals(selected.stableId,GalleryIllustratedSelection.compose(gallery,pages).stableId)
        assertNotEquals(selected.stableId,GalleryIllustratedSelection.compose(gallery,pages.reversed()).stableId)
        assertNotEquals(selected.stableId,GalleryIllustratedSelection.compose(gallery,listOf(pages[0].copy(expectedOriginalBytes=1001L),pages[1])).stableId)
    }
    @Test fun equalSizePublisherRevisionInvalidatesTemporaryBytesButNotOwnerHolds(){
        val first=page("one").copy(observedTag="\"rev-one\"")
        val edited=first.copy(observedTag="\"rev-two\"")
        val before=GalleryIllustratedSelection.compose(gallery,listOf(first,page("two")))
        val after=GalleryIllustratedSelection.compose(gallery,listOf(edited,page("two")))
        assertEquals(before.stableId,after.stableId)
        assertNotEquals(GalleryTransferJournal.identity(first),GalleryTransferJournal.identity(edited))
        assertNotEquals(GalleryTransferJournal.identity(before),GalleryTransferJournal.identity(after))
    }

    @Test fun unrelatedAndRepeatedPagesAreRejected(){
        val p=page("one")
        assertThrows(IllegalArgumentException::class.java){GalleryIllustratedSelection.compose(gallery,listOf(p,p))}
        assertThrows(IllegalArgumentException::class.java){GalleryIllustratedSelection.compose(gallery,listOf(p.copy(galleryStableId="other")))}
        assertThrows(IllegalArgumentException::class.java){GalleryIllustratedSelection.compose(gallery,listOf(p.copy(kind=MediaKind.VIDEO)))}
    }
}
