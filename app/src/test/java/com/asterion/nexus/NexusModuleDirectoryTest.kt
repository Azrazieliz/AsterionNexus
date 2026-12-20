package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusModuleDirectoryTest {
    @Test fun oldSourcesRemainReachableWithoutReturningUnrequestedDirectoryCards(){
        val oldRoutes=listOf("Acquire:Creators","Acquire:Artwork","Acquire:Video")
        for(route in oldRoutes)assertSame(AcquisitionModule.Sources,AcquisitionModule.forRoute(route))
        val visible=AcquisitionModule.visible(setOf("ARTWORK","VIDEOS","UNKNOWN"))
        assertEquals(AcquisitionModule.primary,visible)
        assertFalse(AcquisitionModule.Sources in visible)
        assertTrue(visible.none{it.route in oldRoutes})
    }

    @Test fun onlyRegisteredAudioAddsAnOptionalCardAndRoutesStayUnique(){
        for(areas in listOf(emptySet(),setOf("AUDIO"),setOf("ARTWORK","VIDEOS"),setOf("ARTWORK","VIDEOS","AUDIO"))){
            val visible=AcquisitionModule.visible(areas)
            val extra=if("AUDIO" in areas)listOf(AcquisitionModule.Audio) else emptyList()
            assertEquals(AcquisitionModule.primary+extra,visible)
            val routes=visible.map{it.route}
            assertEquals(routes.size,routes.distinct().size)
            visible.forEach{assertSame(it,AcquisitionModule.forRoute(it.route))}
        }
    }

    @Test fun sourceManagerAndModelsDoNotClaimProviderAreas(){
        assertSame(AcquisitionModule.Sources,AcquisitionModule.forAdaptiveArea("ARTWORK"))
        assertSame(AcquisitionModule.Sources,AcquisitionModule.forAdaptiveArea("VIDEOS"))
        assertSame(AcquisitionModule.Audio,AcquisitionModule.forAdaptiveArea("AUDIO"))
        assertNotEquals(AcquisitionModule.Pixiv.route,AcquisitionModule.Sources.route)
        assertEquals("ARTWORK",AcquisitionModule.Pixiv.indexedArea)
        assertEquals("AUDIO",AcquisitionModule.Audio.indexedArea)
        assertNull(AcquisitionModule.Models.indexedArea)
        assertNull(AcquisitionModule.Sources.indexedArea)
    }
}
