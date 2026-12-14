package com.azrael.galleryflow

import org.junit.Assert.*
import org.junit.Test

class GalleryArchiveTest {
    @Test fun identitySurvivesPagingNotRebinding() {
        fun key(source:SourceId=SourceId.COSPLAYTELE, album:String="a", id:String="b",
                uri:String="content://gallery/photo/12", revision:String="r") =
            GalleryArchive.key(source,album,id,uri,revision)
        val original=key()
        assertEquals(original,key())
        assertNotEquals(original,key(source=SourceId.ADAPTIVE))
        assertNotEquals(original,key(album="c"))
        assertNotEquals(original,key(id="c"))
        assertNotEquals(original,key(uri="content://gallery/photo/13"))
        assertNotEquals(original,key(revision="new"))
        assertNotEquals(key(album="a:b",id="c"),key(album="a",id="b:c"))
        assertFalse(original.contains("content://"))
    }

    @Test fun archiveIncludesAnimatedAndModernImagesButNotVideoOrFakeSuffix() {
        assertEquals("image/gif",GalleryArchive.imageType("still.GiF"))
        assertEquals("image/heif",GalleryArchive.imageType("photo.HEIF"))
        assertEquals("image/jpeg",GalleryArchive.imageType("photo.JPg"))
        assertNull(GalleryArchive.imageType("clip.mp4"))
        assertNull(GalleryArchive.imageType("photo.jpg.part"))
        assertNull(GalleryArchive.imageType("jpg"))
    }
}
