package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusArtworkVisitCoverageTest {
    @Test fun initialEveryOriginalReachesBothSignedEpochScales(){
        for(roles in listOf(listOf("codec","image-flow","analytic-drawing","native-conditioning","edit-localization"),listOf("codec","realistic-image-flow","native-conditioning","edit-localization")))for(size in 1L..11L){
            val weights=NexusArtworkVisitCoverage.weights(roles,size,true,false)
            for(role in listOf("codec","native-conditioning")){
                // Resolve the exact parity rule implemented in the native
                // role-scale-rotation/3 corpus rather than asserting counts alone.
                val byOriginal=Array(size.toInt()){mutableSetOf<String>()}
                for(visit in 0 until weights.getLong(role)){
                    val original=visit%size;val epoch=visit/size
                    val overview=(((original xor epoch) and 1L)==0L)==(role=="native-conditioning")
                    byOriginal[original.toInt()].add(if(overview)"overview" else "detail")
                }
                assertTrue(byOriginal.all{it==setOf("overview","detail")})
            }
            for(role in roles.filterNot{it in setOf("codec","native-conditioning")}) assertEquals(size,weights.getLong(role))
        }
    }
    @Test fun correctionAndIncrementalRetainTheirVisitPolicies(){
        val roles=listOf("codec","image-flow","analytic-drawing","native-conditioning","edit-localization")
        val next=NexusArtworkVisitCoverage.weights(roles,17,false,false)
        assertTrue(roles.all{next.getLong(it)==17L})
        val focused=NexusArtworkVisitCoverage.weights(roles,17,false,true)
        assertEquals(17L,focused.getLong("codec"));assertTrue(roles.drop(1).all{focused.getLong(it)==1L})
        assertTrue(runCatching{NexusArtworkVisitCoverage.weights(roles,Long.MAX_VALUE,true,false)}.isFailure)
    }
}
