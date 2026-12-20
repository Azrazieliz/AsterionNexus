package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCloudFilenameQueryTest {
    @Test fun oneCharacterAndSupplementaryNamesCanSearchAllFolders() {
        val query=NexusCloudFilenameQuery(" 雪 ")
        assertTrue(query.eligible)
        assertEquals("雪",query.term)
        assertEquals(1,query.rank("雪景.jpeg"))
        assertEquals(-1,query.rank("月景.jpeg"))
        val supplementary=NexusCloudFilenameQuery("𠮷")
        assertTrue(supplementary.eligible)
        assertEquals(1,supplementary.rank("𠮷田.mp4"))
        assertFalse(NexusCloudFilenameQuery("　 ").eligible)
    }

    @Test fun sameMatchingFileDoesNotMakeAnEarlierPageTheCurrentQuery() {
        val name="雪景.jpeg"
        val earlier=NexusCloudFilenameQuery("雪景")
        val edited=NexusCloudFilenameQuery(" 雪 ")
        assertTrue(earlier.rank(name)>=0&&edited.rank(name)>=0)
        assertFalse(edited.accepts(earlier.term))
        assertTrue(edited.accepts(NexusCloudFilenameQuery("雪").term))
        assertFalse(edited.accepts(""))
        assertFalse(NexusCloudFilenameQuery(" ").accepts(""))
    }
}
