package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*

class NexusCorpusLibraryScopeTest {
    @Test fun wholeCloudRootIncludesDirectAndNestedFiles(){
        assertTrue(NexusCorpusProtocol.inside("/","/image.png"))
        assertTrue(NexusCorpusProtocol.inside("/","/Art/Artworks/a.png"))
        assertFalse(NexusCorpusProtocol.inside("/Art","/Artwork/a.png"))
        assertFalse(NexusCorpusProtocol.inside("/","relative"))
    }
    @Test fun inheritedReadDoesNotRequireSeparatePurposeGrant(){
        val scope=NexusCorpusConsent.Scope("fixture","nexus","signer","registry-all","","*",
            listOf("library_read"),true,Long.MAX_VALUE,true)
        assertTrue(scope.allowsPurpose("recognition"))
        assertTrue(scope.allowsPurpose("train_owned_candidate"))
        assertTrue(scope.allowsCanonicalRead())
        assertFalse(scope.copy(inherited=false).allowsPurpose("recognition"))
    }
}
