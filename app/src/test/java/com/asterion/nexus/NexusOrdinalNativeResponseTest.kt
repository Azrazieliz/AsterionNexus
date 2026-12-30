package com.asterion.nexus

import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class NexusOrdinalNativeResponseTest {
    private fun pairs()=(0..7).map{i->NexusOrdinalNativeResponse.Choice("pair-$i","p-$i","q-$i",
        listOf(.70+.02*i),listOf(.12+.02*i))}
    private fun target()=(0..5).map{i->val x=.15+.70*i/5
        NexusObservedPreferenceRegressor.Observation("target-$i","rating-$i",(140*x-100).roundToInt(),listOf(x))}
    @Test fun independentlySealedTargetTurnsAnOrdinalCoordinateIntoQualifiedAppreciation(){
        val result=checkNotNull(NexusSharedRepresentationTransfer.estimateOrdinal(target(),pairs(),listOf(.25)))
        assertTrue(result.independentlyQualified)
        assertTrue(result.rating< -50&&result.confidence>.5)
        assertTrue(result.error<result.neutralError&&result.error<result.targetOnlyError)
        assertTrue(result.references.any{it.startsWith("rating-")})
        assertTrue(result.references.any{it.startsWith("pair-")})
    }
    @Test fun actualOrdinalChoiceAloneCannotBecomeNumericalRating(){
        val learned=checkNotNull(NexusOrdinalNativeResponse.Model.fit(pairs(),emptySet()))
        assertTrue(learned.first.predict(listOf(.75))!!.feature>learned.first.predict(listOf(.25))!!.feature)
        assertNull(NexusSharedRepresentationTransfer.estimateOrdinal(emptyList(),pairs(),listOf(.25)))
        val repeated=pairs().map{it.copy(preferredCohort="same-preferred",otherCohort="same-other")}
        assertNull(NexusOrdinalNativeResponse.Model.fit(repeated,emptySet()))
        val overlap=pairs().mapIndexed{i,p->p.copy(preferredCohort=target()[i%6].cohort)}
        assertNull(NexusSharedRepresentationTransfer.estimateOrdinal(target(),overlap,listOf(.25)))
    }
    @Test fun contradictorySameContextRatingsAndUnsupportedNativeInputsDoNotAcquireFalseAuthority(){
        assertNull(NexusSharedRepresentationTransfer.estimateOrdinal(target().map{it.copy(score=-it.score)},pairs(),listOf(.25)))
        assertNull(NexusSharedRepresentationTransfer.estimateOrdinal(target(),pairs(),listOf(10.0)))
    }
}
