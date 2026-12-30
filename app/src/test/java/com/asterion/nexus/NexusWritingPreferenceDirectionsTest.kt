package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWritingPreferenceDirectionsTest {
    private val learner=NexusWritingPreferenceDirections
    private fun source(i:Int,high:Boolean,revision:String="same-parser",rating:Int=if(high)90 else 20,
                       cohort:String="book-group-$i",space:String=NexusLiteraryRepresentation.PREFIX+"claims"):NexusWritingPreferenceDirections.Source{
        val x=DoubleArray(140)
        x[0]=if(high)0.2 else 0.8;x[2]=if(high)0.8 else 0.2
        x[7]=0.5;x[10]=0.4+(i%3)*0.02;x[20]=0.2+(i%2)*0.01
        return NexusWritingPreferenceDirections.Source(cohort,"rated-$i","vector-$i","receipt-$i",space,revision,x.toList(),rating)
    }
    private val rows=(1..96).map{i->source(i,i%2==0)}
    @Test fun independentlyRatedWholeBookComparisonInformsOnlyOptionalOriginalDirection(){
        val learned=learner.learn(rows)!!
        assertEquals("quoted-claims",learned.getString("axis"))
        assertEquals(1,learned.getInt("direction"))
        assertFalse(learned.getBoolean("ownerInstruction"))
        assertFalse(learned.getBoolean("causalInterpretation"))
        assertTrue(learned.getDouble("sealedSignProbability")<=0.05)
        assertTrue(learned.getString("optionalDirection").contains("quoted speech"))
        val refs=mutableSetOf<String>()
        for(key in listOf("calibrationComparisons","sealedComparisons")){
            val pairs=learned.getJSONArray(key)
            for(i in 0 until pairs.length())for(side in listOf("higherObservedCoordinate","lowerObservedCoordinate")){
                val w=pairs.getJSONObject(i).getJSONObject(side)
                assertTrue(refs.add(w.getString("cohort")))
                assertTrue(w.getString("ratingEvent").startsWith("rated-"))
                assertTrue(w.getString("vectorEvent").startsWith("vector-"))
            }
        }
        assertTrue(learner.brief(learned).contains("not an instruction"))
        assertFalse(learner.brief(learned).contains("Consider letting"))
    }
    @Test fun noFalseDirectionFromCopiedSourcesOrUnqualifiedOrMixedParserEvidence(){
        assertNull(learner.learn(rows.map{it.copy(cohort="one-book")}))
        assertNull(learner.learn(rows.map{it.copy(rating=60)}))
        assertNull(learner.learn(rows.mapIndexed{i,r->r.copy(revision="parser-$i")}))
        assertNull(learner.learn(rows.take(6)))
    }
    @Test fun contradictoryFutureIndependentJudgementsAbstain(){
        // All observed measurements stay identical; the owner outcomes in
        // the sealed cohort stratum are the opposite of calibration.
        fun hash(id:String)=java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString(""){"%02x".format(it)}
        val sealed=rows.map{it.cohort}.sortedBy(::hash).filterIndexed{i,_->i%3==0}.toSet()
        assertNull(learner.learn(rows.map{if(it.cohort in sealed)it.copy(rating=100-it.rating)else it}))
    }
}
