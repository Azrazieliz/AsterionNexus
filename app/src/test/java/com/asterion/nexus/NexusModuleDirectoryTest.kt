package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusModuleDirectoryTest {
    @Test fun auxiliaryRoutesAreReachableOnceWithOrWithoutRegistrations(){
        val extra=listOf(AcquisitionModule.Video,AcquisitionModule.Artwork,AcquisitionModule.Audio)
        for(mask in 0..7){
            val registered=extra.filterIndexed{index,_->mask and (1 shl index)!=0}
            val areas=registered.map{requireNotNull(it.indexedArea)}.toSet()
            val visible=AcquisitionModule.visible(areas)
            val setup=AcquisitionModule.setup(areas)
            assertEquals(AcquisitionModule.primary+registered,visible)
            assertEquals(extra-registered.toSet(),setup)
            val routes=(visible+setup).map{it.route}
            assertEquals(routes.size,routes.distinct().size)
            (visible+setup).forEach{assertSame(it,AcquisitionModule.forRoute(it.route))}
            assertTrue(AcquisitionModule.Pixiv in visible)
        }
    }
    @Test fun independentSitesDoNotAliasPixivAccounts(){
        val independent=AcquisitionModule.forAdaptiveArea("ARTWORK")
        assertSame(AcquisitionModule.Artwork,independent)
        assertNotEquals(AcquisitionModule.Pixiv.route,independent?.route)
        assertEquals(AcquisitionModule.primary,AcquisitionModule.visible(setOf("UNKNOWN","ADULT")))
    }
}
