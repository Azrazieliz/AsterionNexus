package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusEpisodeStoragePhasesTest {
    @Test fun selectedTracksDoNotInflatePublicationOrIntroduceTheFormerEightGiBLimit(){
        val video=5L shl 30
        val selected=12L shl 30
        val index=1L shl 20
        assertEquals(video+selected+index,NexusVideoExport.phaseBytes(video,selected,index))
        assertEquals(video+index,NexusVideoExport.phaseBytes(video,0L,index))
        assertThrows(ArithmeticException::class.java){NexusVideoExport.phaseBytes(Long.MAX_VALUE,1L)}
        assertThrows(IllegalArgumentException::class.java){NexusVideoExport.phaseBytes(0L,-1L)}
    }
}
