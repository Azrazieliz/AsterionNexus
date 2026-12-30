package com.asterion.nexus

import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class NexusSharedRepresentationTransferTest {
    private fun observation(prefix:String,i:Int,x:Double,score:Int)=NexusObservedPreferenceRegressor.Observation(
        "$prefix-$i","$prefix-event-$i",score,listOf(x))
    private fun source()=(0..23).map{i->val x=i/23.0;observation("source",i,x,(180*x-90).roundToInt())}
    private fun target(n:Int,orientation:Int=1,offset:Int=20)=(0 until n).map{i->
        val x=.15+.70*i/(n-1);observation("target",i,x,(orientation*(140*x-70)+offset).roundToInt())
    }
    @Test fun independentSparseTargetSealLearnsDirectionAndMayProduceQualifiedSignedRating(){
        val foreign=source();val held=target(6)
        val positive=checkNotNull(NexusSharedRepresentationTransfer.estimate(held,foreign,listOf(.60)))
        val reversed=checkNotNull(NexusSharedRepresentationTransfer.estimate(target(6,-1),foreign,listOf(.60)))
        assertTrue(positive.independentlyQualified&&reversed.independentlyQualified)
        assertEquals(3,positive.sealedCohorts)
        assertTrue(positive.error<positive.neutralError&&positive.error<positive.targetOnlyError)
        assertTrue(positive.rating>20&&reversed.rating<20)
        assertTrue(positive.confidence>.5)
        val disliked=checkNotNull(NexusSharedRepresentationTransfer.estimate(target(6,1,-30),foreign,listOf(.25)))
        assertTrue(disliked.independentlyQualified)
        assertTrue(disliked.rating< -50&&disliked.confidence>.5)
        assertTrue(disliked.references.any{it.startsWith("target-event")})
        assertTrue(disliked.references.any{it.startsWith("source-event")})
    }
    @Test fun earlyCrossFitGrantsStudyNotAcceptedRating(){
        val early=target(3)
        assertTrue(NexusSharedRepresentationTransfer.admitsStudy(early,source()))
        val forecast=checkNotNull(NexusSharedRepresentationTransfer.estimate(early,source(),listOf(.6)))
        assertFalse(forecast.independentlyQualified)
        assertEquals(0,forecast.sealedCohorts)
        assertNull(NexusSharedRepresentationTransfer.estimate(emptyList(),source(),listOf(.6)))
    }
    @Test fun noSourceCohortLeakageOrExtrapolatedSupport(){
        val held=target(6)
        val overlap=source().mapIndexed{i,observation->observation.copy(cohort=held[i%held.size].cohort)}
        assertNull(NexusSharedRepresentationTransfer.estimate(held,overlap,listOf(.60)))
        assertNull(NexusSharedRepresentationTransfer.estimate(held,source(),listOf(10.0)))
        val flat=held.map{it.copy(score=0)}
        assertNull(NexusSharedRepresentationTransfer.estimate(flat,source(),listOf(.60)))
    }
}
