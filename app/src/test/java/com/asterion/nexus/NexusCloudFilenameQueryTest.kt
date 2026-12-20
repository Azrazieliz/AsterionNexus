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
    @Test fun folderAndNewPlaybackContinuationUseTheSameUnicodeNamePredicate(){
        val query="  épisode 07  "
        val original="Ｅ́pisode_０７.mp4"
        val different="Ｅ́pisode_０８.mp4"
        val current=NexusCloudFilenameQuery(query)
        assertTrue(current.matches(original))
        assertFalse(current.matches(different))
        val old=NexusCloudPlaybackCursor("selected","/Library",query,"video",2,3,
            "/Library/edge.mp4","",folderId=9007199254740993L)
        val new=old.copy(foldedFilenameQuery=true)
        val restored=NexusCloudPlaybackCursor.decode(new.encode())
        assertEquals(new,restored)
        assertEquals(old.folderId,restored.folderId)
        assertEquals(current.matches(original),restored.matchesFilename(original))
        assertFalse(restored.matchesFilename(different))

        val legacy=org.json.JSONObject(old.encode()).apply{remove("foldedFilenameQuery")}
        val legacyRestored=NexusCloudPlaybackCursor.decode(legacy.toString())
        assertEquals(old,legacyRestored)
        assertFalse(legacyRestored.matchesFilename(original))
        assertFalse(runCatching{NexusCloudPlaybackCursor.decode(legacy.put("foldedFilenameQuery","true").toString())}.isSuccess)
    }
}
