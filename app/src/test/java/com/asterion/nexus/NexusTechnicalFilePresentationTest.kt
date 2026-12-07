package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusTechnicalFilePresentationTest {
    @Test fun technicalCollectionsUseCompactRows(){
        assertTrue(NexusFolderPolicy.compactFiles("Assets",0,0))
        assertTrue(NexusFolderPolicy.compactFiles("Audio",0,10))
        assertTrue(NexusFolderPolicy.technicalFile("/Assets/model.blend","application/octet-stream"))
        assertTrue(NexusFolderPolicy.technicalFile("/Apps/collection.zip","application/zip"))
        assertTrue(NexusFolderPolicy.compactFiles("All",5,5))
        assertFalse(NexusFolderPolicy.compactFiles("All",0,0))
        assertFalse(NexusFolderPolicy.compactFiles("All",3,5))
    }
    @Test fun visualAndReadingModesAreNotReplacedByFileLists(){
        assertFalse(NexusFolderPolicy.technicalFile("/Art/picture.png","image/png"))
        assertFalse(NexusFolderPolicy.technicalFile("/Books/story.epub","application/epub+zip"))
        assertFalse(NexusFolderPolicy.technicalFile("/Books/comic.cbr","application/octet-stream"))
        assertFalse(NexusFolderPolicy.compactFiles("Images",5,5))
        assertFalse(NexusFolderPolicy.compactFiles("Books",5,5))
        assertFalse(NexusFolderPolicy.compactFiles("Videos",5,5))
    }
}
