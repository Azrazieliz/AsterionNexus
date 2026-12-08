package com.azrael.pixivdumpsync

import org.junit.Test
import org.junit.Assert.*

class NexusBookOutputPolicyTest {
    @Test fun writtenAndIllustratedFormatsAreDistinct(){
        NexusBookOutputPolicy.requireName("BOOKS","novel.epub")
        NexusBookOutputPolicy.requireName("COMICS","manga.zip")
        NexusBookOutputPolicy.requireName("COMICS","manga.cbz")
        assertTrue(runCatching{NexusBookOutputPolicy.requireName("BOOKS","novel.pdf")}.isFailure)
        assertTrue(runCatching{NexusBookOutputPolicy.requireName("BOOKS","novel.zip")}.isFailure)
        assertTrue(runCatching{NexusBookOutputPolicy.requireName("COMICS","manga.epub")}.isFailure)
        assertTrue(runCatching{NexusBookOutputPolicy.requireName("COMICS","manga.rar")}.isFailure)
        NexusBookOutputPolicy.requireName("ASSETS","document.pdf")
    }
}
