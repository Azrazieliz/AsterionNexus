package com.asterion.nexus

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class NexusWritingInitialPlanningTest {
    private val dir=listOf(File("src/main/assets"),File("app/src/main/assets")).first{it.isDirectory}
    private fun assets(graph:NexusWritingGraphProfiles)=File(dir,graph.fullAsset).readBytes()
    @Test fun resourcePlanningUsesExactLargerSourceGraphWhenActualEnvelopeAdmitsAndPreservesSmallFallback(){
        val legacy=NexusWritingGraphProfiles.LEGACY;val specialist=NexusWritingGraphProfiles.SPECIALIST
        val low=NexusWritingInitialPlanning.estimate(legacy,256,4,assets(legacy))
        val high=NexusWritingInitialPlanning.estimate(specialist,256,4,assets(specialist))
        assertTrue(high.minimumDenseSliceWork>low.minimumDenseSliceWork&&high.storage>low.storage&&high.working>low.working)
        assertEquals(specialist,NexusWritingInitialPlanning.choose(high.storage,high.working,high.minimumDenseSliceWork,256,4,::assets)?.graph)
        assertEquals(legacy,NexusWritingInitialPlanning.choose(high.storage,high.working,low.minimumDenseSliceWork,256,4,::assets)?.graph)
        assertEquals(legacy,NexusWritingInitialPlanning.choose(high.storage,low.working,high.minimumDenseSliceWork,256,4,::assets)?.graph)
        assertNull(NexusWritingInitialPlanning.choose(low.storage,low.working-1,high.minimumDenseSliceWork,256,4,::assets))
        assertNull(NexusWritingInitialPlanning.choose(low.storage-1,high.working,high.minimumDenseSliceWork,256,4,::assets))
        println("Exact unsigned neutral graph planning: legacy dense slice floor ${low.minimumDenseSliceWork}, specialist ${high.minimumDenseSliceWork}; working ${low.working}/${high.working}, storage ${low.storage}/${high.storage}")
    }
    @Test fun completeLongerSourceIncreasesActualDerivedWorkAndAlteredGraphCannotEnroll(){
        val graph=NexusWritingGraphProfiles.LEGACY;val raw=assets(graph)
        val short=NexusWritingInitialPlanning.estimate(graph,256,4,raw)
        val long=NexusWritingInitialPlanning.estimate(graph,512,4,raw)
        assertTrue(long.minimumDenseSliceWork>short.minimumDenseSliceWork)
        val altered=raw.clone().also{it[it.lastIndex]=(it.last().toInt() xor 1).toByte()}
        assertThrows(IllegalArgumentException::class.java){NexusWritingInitialPlanning.estimate(graph,256,4,altered)}
    }
}
