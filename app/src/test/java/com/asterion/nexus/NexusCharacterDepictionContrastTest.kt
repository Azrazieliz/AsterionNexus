package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCharacterDepictionContrastTest {
    private val learner=NexusCharacterDepictionContrast
    private fun observation(i:Int,style:String,score:Int,stamp:Long,character:String="favorite",series:String="verified-series",cohort:String="cohort-$i",
                            composition:String="wide",scope:Map<String,String> = emptyMap()):NexusCharacterDepictionContrast.Observation {
        fun facet(role:String,key:String,value:String)=NexusPersonalUnderstanding.Facet(role,key,value)
        val work=NexusPersonalUnderstanding.Work("artworks","sha:"+i.toString(16).padStart(64,'0'),cohort,
            listOf(facet("subject","character",character),facet("subject","series",series),facet("treatment","style",style),facet("composition","composition",composition)),scope)
        return NexusCharacterDepictionContrast.Observation(work,NexusCharacterDepictionContrast.Subject(character,series,"proof-$i"),"rating-$i",score,stamp)
    }
    private val examples=(1..8).map{i->observation(i,if(i%2==0)"dynamic" else "flat",if(i%2==0)92 else 20,i.toLong())}
    @Test fun sameFavoriteDifferentDepictionDoesNotVoteOnIdentity(){
        val r=learner.study(examples)!!
        assertFalse(r.getBoolean("numericIdentityVote"));assertFalse(r.getBoolean("causeEstablished"))
        val contrast=r.getJSONArray("depictionContrasts").getJSONObject(0)
        assertEquals("same-subject-observed-depiction-contrast",contrast.getString("kind"))
        assertTrue(contrast.getBoolean("temporalOverlap"));assertEquals(4,contrast.getInt("independentPairs"))
        assertEquals(72.0,contrast.getDouble("meanWholeWorkContrast"),0.01)
        assertTrue(contrast.getJSONObject("heldObservedDepiction").has("composition:composition"))
        assertTrue(r.getJSONArray("evidenceReferences").length()>=6)
    }
    @Test fun distinctCharactersOrContextsAndChronologicalShiftAreNotDepictionCauses(){
        assertNull(learner.study(examples.mapIndexed{i,x->if(i%2==0)x.copy(subject=x.subject.copy(character="different"))else x}))
        assertNull(learner.study(examples.mapIndexed{i,x->if(i%2==0)x.copy(work=x.work.copy(context=mapOf("project" to "different")))else x}))
        assertNull(learner.study(examples.mapIndexed{i,x->if(i%2==0)x.copy(stamp=100L+i)else x.copy(stamp=200L+i)}))
        assertNull(learner.study(examples.map{it.copy(work=it.work.copy(cohort="same-mirror"))}))
    }
    @Test fun identityComparisonRequiresReviewedSameSeriesAndMatchedKnownDepiction(){
        val favorite=observation(100,"dynamic",92,100)
        val other=observation(101,"dynamic",55,101,"other")
        assertTrue(learner.comparableIdentity(favorite,other))
        assertFalse(learner.comparableIdentity(favorite,other.copy(work=other.work.copy(facets=other.work.facets.filter{it.key!="style"}))))
        assertFalse(learner.comparableIdentity(favorite,observation(102,"flat",10,102,"other")))
        assertFalse(learner.comparableIdentity(favorite,observation(103,"dynamic",10,103,"other",series="different-series")))
        assertFalse(learner.comparableIdentity(favorite,observation(104,"dynamic",10,104,"other",composition="close")))
    }
}
