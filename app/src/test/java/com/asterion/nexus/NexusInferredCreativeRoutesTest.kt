package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusInferredCreativeRoutesTest {
    private val routes=NexusInferredCreativeRoutes
    private fun pair(producer:String,writer:String)=NexusInferredCreativeRoutes.Pairing(producer,writer)
    @Test fun missingWritingDoesNotBlockCompatibleSpecialists(){
        for(profile in listOf("E01","E02","E03","E04","E05"))assertEquals(listOf(pair("native","")),routes.ordered(profile,"native",null,true))
        for(profile in listOf("E06","E07"))assertTrue(routes.ordered(profile,"native",null,false).isEmpty())
    }
    @Test fun independentVisualRouteAndOptionalVocalDirectionHaveDistinctPriority(){
        assertEquals(listOf(pair("art",""),pair("art","writer")),routes.ordered("E01","art","writer",true))
        assertEquals(listOf(pair("music","writer"),pair("music","")),routes.ordered("E05","music","writer",true))
        assertEquals(listOf(pair("voice","writer")),routes.ordered("E06","voice","writer",false))
    }
    @Test fun rejectedWritingRouteDoesNotMaskIndependentRouteAndExactRecoveryIsPreserved(){
        val available=routes.ordered("E04","native","writer",true)
        val direct=pair("native","")
        val written=pair("native","writer")
        assertEquals(listOf(direct),routes.admissible(available,{it==written}))
        assertEquals(listOf(written),routes.admissible(available,{it==direct}))
        assertEquals(listOf(direct),routes.admissible(available,{false},direct))
        assertTrue(routes.admissible(available,{it==direct},direct).isEmpty())
    }
}
