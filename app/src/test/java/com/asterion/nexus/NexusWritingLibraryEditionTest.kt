package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWritingLibraryEditionTest {
    private val novel=NexusWritingCreative.Kind.NOVEL
    @Test fun ordinaryAndIndependentCompleteNovelsTakeTheReaderEditionRoute(){
        assertTrue(NexusWritingLibrary.readingEdition(novel,true,false,false,false))
        assertTrue(NexusWritingLibrary.readingEdition(novel,true,true,false,false))
    }
    @Test fun incompleteAndNonBookWorksRemainEditableText(){
        assertFalse(NexusWritingLibrary.readingEdition(novel,false,false,false,false))
        assertFalse(NexusWritingLibrary.readingEdition(novel,false,true,false,false))
        assertFalse(NexusWritingLibrary.readingEdition(NexusWritingCreative.Kind.LYRICS,true,false,false,false))
        assertFalse(NexusWritingLibrary.readingEdition(NexusWritingCreative.Kind.GAME,true,true,false,false))
    }
    @Test fun exactHistoricalTextDeliverySurvivesButAnExistingBookResumes(){
        assertFalse(NexusWritingLibrary.readingEdition(novel,true,false,true,false))
        assertTrue(NexusWritingLibrary.readingEdition(novel,true,false,true,true))
    }
}
