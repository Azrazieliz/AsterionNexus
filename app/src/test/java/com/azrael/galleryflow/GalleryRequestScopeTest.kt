package com.azrael.galleryflow

import org.junit.Assert.*
import org.junit.Test

class GalleryRequestScopeTest {
    private val root=EntityRecord(SourceId.FOUR_K_HD,"site:all","4KHD","https://www.4khd.com/",
        "site",false,false,null,null,null)
    private val other=root.copy(source=SourceId.BUONDUA,canonicalUrl="https://buondua.net/albums")
    private val sibling=root.copy(entityId="custom",canonicalUrl="https://www.4khd.com/custom/")
    private val saved=listOf(root,other,sibling)

    @Test fun manualRequestDoesNotRequireOrEnableRecurringConsent(){
        assertTrue(GalleryRequestScope.select(saved,null,null,null){true}.isEmpty())
        assertEquals(listOf(root),GalleryRequestScope.select(saved,"site:all","4khd.com","4khd"){
            error("A manual request must not grant automatic access")
        })
        assertFalse(root.selected)
        assertFalse(root.liveEnabled)
        assertNull(GalleryRequestScope.exact(saved,"site:all",null,null))
        assertNull(GalleryRequestScope.exact(saved,"site:all","4khd.com","buondua"))
        assertNull(GalleryRequestScope.exact(saved,"site:all","4khd.com","generic"))
    }

    @Test fun hostOnlyLegacyJobNeverBecomesAnAdditionalCreatorGrant(){
        assertEquals(root,GalleryRequestScope.exact(saved,null,"4khd.com",null))
        assertEquals(other,GalleryRequestScope.exact(saved,null,"buondua.com","buondua"))
        assertNull(GalleryRequestScope.exact(listOf(sibling),null,"4khd.com",null))
        assertFalse(GalleryRequestScope.sameSelection(sibling.canonicalUrl,GalleryRequestScope.saved(root)))
        assertTrue(GalleryRequestScope.sameSelection("https://buondua.com/",GalleryRequestScope.saved(other)))
        assertTrue(GalleryRequestScope.sameSelection(sibling.canonicalUrl.trimEnd('/'),GalleryRequestScope.saved(sibling)))
        assertFalse(GalleryRequestScope.sameSelection(sibling.canonicalUrl+"?page=2",GalleryRequestScope.saved(sibling)))
    }

    @Test fun missingLiveBoundaryCannotMoveTheCursor(){
        fun row(id:String)=GalleryRef(root.source,id,root.entityId,root.canonicalUrl+id,id)
        val rows=sequenceOf(row("b"),row("a"))
        assertEquals(listOf(row("b")),GalleryRequestScope.checkedHead(rows,null))
        assertEquals(listOf(row("b")),GalleryRequestScope.checkedHead(rows,"a"))
        assertTrue(GalleryRequestScope.checkedHead(rows,"b").isEmpty())
        assertTrue(runCatching{GalleryRequestScope.checkedHead(rows,"deleted")}.exceptionOrNull() is AdapterException)
        assertTrue(runCatching{GalleryRequestScope.checkedHead(emptySequence(),"old")}.exceptionOrNull() is AdapterException)
        val long=(1..110).asSequence().map{row(it.toString())}
        assertEquals(100,GalleryRequestScope.checkedHead(long,"101").size)
        assertTrue(runCatching{GalleryRequestScope.checkedHead(long,"102")}.exceptionOrNull() is AdapterException)
    }

    @Test fun signatureDoesNotCollapseFieldSeparators(){
        val first=GalleryRequestLedger.Request(SyncMode.LIVE,"same|value","host")
        val next=first.copy(entityId="same",siteHost="value|host")
        assertNotEquals(first.signature(),next.signature())
    }
}
