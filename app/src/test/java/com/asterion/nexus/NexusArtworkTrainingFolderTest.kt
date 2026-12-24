package com.asterion.nexus

import org.asterion.runtime.NexusCorpusStore
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkTrainingFolderTest {
    private fun asset(path:String)=JSONObject().put("metadata",JSONObject().put("sourceKind","terabox").put("relativePath",path))
    private fun default(name:String)=JSONObject().put("kind","category").put("name",name)
    @Test fun defaultsSeparateIllustrationAndCosplayIncludingNestedFolders(){
        assertTrue(NexusCorpusStore.artworkFolderMatches(asset("Library/Artwork/Series/one.png"),default("Artwork")))
        assertFalse(NexusCorpusStore.artworkFolderMatches(asset("Library/Cosplay/Series/one.png"),default("Artwork")))
        assertTrue(NexusCorpusStore.artworkFolderMatches(asset("Library/COSPLAY/Series/one.png"),default("Cosplay")))
        assertFalse(NexusCorpusStore.artworkFolderMatches(asset("Library/Artwork/Cosplay/one.png"),default("Artwork")))
        assertFalse(NexusCorpusStore.artworkFolderMatches(asset("Library/Other/Cosplay.png"),default("Cosplay")))
    }
    @Test fun explicitFolderOverridesDefaultWithoutMatchingSiblingPrefixes(){
        val chosen=JSONObject().put("kind","folder").put("path","/Library/Reference")
        assertTrue(NexusCorpusStore.artworkFolderMatches(asset("Library/Reference/a/b.png"),chosen))
        assertFalse(NexusCorpusStore.artworkFolderMatches(asset("Library/References/b.png"),chosen))
        assertFalse(NexusCorpusStore.artworkFolderMatches(asset("Library/Cosplay/b.png"),chosen))
    }
}
