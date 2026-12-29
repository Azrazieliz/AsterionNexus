package com.asterion.nexus

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class NexusObservedPreferenceRegressorTest {
    private fun work(i:Int,x:Double,y:Double,revision:String="native-fixture-revision",
                     domain:String="audio",cohort:String="native-cohort-$i"):NexusPersonalUnderstanding.Work {
        val sha=i.toString(16).padStart(64,'0')
        return NexusPersonalUnderstanding.Work(domain,"sha:$sha",cohort,
            representations=listOf(NexusPersonalUnderstanding.Representation("native-observed-fixture",revision,sha,listOf(x,y,0.2),"verified-fixture:$sha")))
    }
    private fun rows(domain:String="audio")=(0 until 8).flatMap{x->(0 until 8).map{y->
        val a=(2*x-7)/7.0;val b=(2*y-7)/7.0;val i=1+x*8+y
        NexusPersonalUnderstanding.Example(work(i,a,b,domain=domain),(50+44*a*b).roundToInt(),"real-rating-fixture-$i")
    }}
    @Test fun ordinaryPredictionLearnsSignedContinuousInteractionsAndCorrections(){
        val actual=rows()
        val high=NexusPersonalUnderstanding.Transfer.predict(work(401,0.8,0.75),actual,1)!!
        val low=NexusPersonalUnderstanding.Transfer.predict(work(402,0.8,-0.75),actual,1)!!
        assertEquals("native-signed-interaction-regression",high.family)
        assertEquals("native-signed-interaction-regression",low.family)
        assertTrue(high.reason.contains("competing family"))
        assertTrue(abs(high.rating-76)<=8)
        assertTrue(abs(low.rating-24)<=8)
        assertTrue(high.evidenceReferences.all{it.startsWith("real-rating-fixture-")})
        // Genuine owner correction changes every contributing score and the
        // immutable evidence identity. An earlier qualified fit cannot leak.
        val revised=actual.map{it.copy(score=100-it.score,event=it.event+"-corrected")}
        val corrected=NexusPersonalUnderstanding.Transfer.predict(work(401,0.8,0.75),revised,2)!!
        assertEquals("native-signed-interaction-regression",corrected.family)
        assertTrue(abs(corrected.rating-24)<=8)
        assertEquals(2L,corrected.revision)
    }
    @Test fun learnedSpaceDoesNotCrossMediaRevisionOrUnsupportedSparseEvidence(){
        val actual=rows()
        assertNull(NexusPersonalUnderstanding.Transfer.predict(work(403,0.8,0.75,revision="different-actual-edition"),actual,1))
        assertNull(NexusPersonalUnderstanding.Transfer.predict(work(403,0.8,0.75,domain="books"),actual,1))
        val sparse=NexusPersonalUnderstanding.Transfer.predict(work(403,0.8,0.75),actual.take(8),1)
        assertFalse(sparse?.family=="native-signed-interaction-regression")
        // Repeated editions cannot supply independent qualification groups.
        val repetitions=actual.map{it.copy(work=it.work.copy(cohort="one-owned-work"))}
        assertNull(NexusPersonalUnderstanding.Transfer.predict(work(403,0.8,0.75),repetitions,1))
    }
    @Test fun incomparableContextsDoNotBecomeOneLearnedAbsolutePreference(){
        val purpose=mapOf("purpose" to "relaxation")
        val project=mapOf("project" to "technical study")
        val first=rows().map{it.copy(work=it.work.copy(context=purpose))}
        val other=rows().mapIndexed{i,example->
            val values=example.work.representations.single().values
            example.copy(work=work(800+i,values[0],values[1]).copy(context=project),score=100-example.score,event="technical-$i")
        }
        val query=work(403,0.8,0.75)
        val a=NexusPersonalUnderstanding.Transfer.predict(query.copy(context=purpose),first+other,1)!!
        assertEquals("native-signed-interaction-regression",a.family)
        assertTrue(a.rating>65)
        val conflict=NexusPersonalUnderstanding.Transfer.predict(query.copy(context=purpose+project),first+other,1)
        assertFalse(conflict?.family=="native-signed-interaction-regression")
    }
    @Test fun exactRegressorBalancesCohortsAndDeclinesOutOfSupport(){
        val data=rows().map{
            NexusObservedPreferenceRegressor.Observation(it.work.cohort,it.event,it.score,it.work.representations.single().values)
        }
        val model=NexusObservedPreferenceRegressor.Model.fit(data)!!
        val baseline=model.predict(listOf(0.8,0.75,0.2))!!
        val copies=(1..30).map{data.first().copy(event="copy-$it")}
        val repeated=NexusObservedPreferenceRegressor.Model.fit(data+copies)!!.predict(listOf(0.8,0.75,0.2))!!
        assertEquals(baseline.rating,repeated.rating,1e-8)
        assertNull(model.predict(listOf(0.8,0.75,1.0)))
        assertNull(model.predict(listOf(3.0,0.75,0.2)))
        assertNull(model.predict(listOf(0.8,0.75)))
    }
}
