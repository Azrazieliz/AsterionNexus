package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class CreatorArchiveCoverageTest {
    private val creator=ArchiveCreator(CreatorArchiveHost.KEMONO,"gumroad","owned","Owned")

    @Test fun rejectedRowsCannotManufactureAShortPage(){
        val page=CreatorArchives.parsePage("""[{"id":"one"},{"id":"two","user":"foreign"}]""",creator)
        assertEquals(1,page.posts.size)
        assertEquals(2,page.rows)
        assertTrue(page.incomplete)
        assertThrows(IllegalStateException::class.java){page.advance(0)}
        assertTrue(CreatorArchives.parsePage("""{"posts":[],"has_more":true}""",creator).incomplete)
        assertTrue(CreatorArchives.parsePage("""{"posts":[],"error":"unavailable"}""",creator).incomplete)
        assertThrows(IllegalArgumentException::class.java){CreatorArchives.parsePage("{}",creator)}
    }

    @Test fun everyAttachmentRemainsSelectableAndTheCursorIsNotAnArbitraryCap(){
        val files=(0..175).joinToString(","){"""{"path":"/aa/photo-$it.png"}"""}
        val page=CreatorArchives.parsePage("""[{"id":"own","attachments":[$files]}]""",creator)
        assertEquals(176,page.posts.single().files.size)
        assertNull(page.advance(0))
        val many=(0..49).joinToString(","){"""{"id":"post$it"}"""}
        assertEquals(50050L,CreatorArchives.parsePage("[$many]",creator).advance(50000L))
    }

    @Test fun aSpecificPostCannotEnrollTheWholeCreatorOrBorrowAnotherHost(){
        assertNull(CreatorArchives.parseCreatorUrl(creator.url+"/post/42"))
        assertNull(CreatorArchives.parseCreatorUrl(creator.url+"?view=one"))
        assertEquals(creator.url,CreatorArchives.parseCreatorUrl(creator.url+"/posts")?.url)
        assertNull(CreatorArchives.fileUrl(creator.host,"https://file.pawchive.pw/data/aa/one.png"))
        assertNull(CreatorArchives.fileUrl(creator.host,"https://n4.kemono.cr/data/aa/one.png?token=temporary"))
        assertNull(CreatorArchives.fileUrl(creator.host,"/data/%2e%2e/one.png"))
    }
}
