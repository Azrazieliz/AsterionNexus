package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusPreferenceExplorationEvidenceTest {
    private val study=NexusPreferenceExplorationEvidence
    private val choice=NexusDownloadPreferenceChoice
    private val a=NexusConditionalPreference.Axis("composition",true)
    private val b=NexusConditionalPreference.Axis("style",true)
    private val query=mapOf(a to "wide",b to "ink")
    private fun cell(x:String,y:String,score:Int,id:String)=List(2){i->NexusConditionalPreference.Observation("$id-$i","rating-$id-$i",score,mapOf(a to x,b to y))}
    private val rows=cell("close","ink",80,"x")+cell("wide","wash",74,"y")+cell("close","wash",20,"z")

    @Test fun missingContrastCellCreatesAnEvidenceBoundOpportunityNotAScore() {
        val signal=study.contrast(query,rows)!!
        assertEquals(6,signal.support)
        assertEquals(0,signal.presentTargetCohorts)
        assertEquals(6,signal.references.distinct().size)
        assertEquals(60.0,signal.magnitude,0.01)
        assertNull(study.contrast(query,rows+cell("wide","ink",92,"known")))
        assertNull(study.contrast(query,rows.filter{it.axes[b]!="wash"}))
        assertNull(study.contrast(query,rows.map{it.copy(cohort="single-group")}))
        assertNull(study.contrast(query,rows.map{it.copy(score=70)}))
    }

    @Test fun historyRequiresSustainedIndependentPreFeedbackOutcomes() {
        val all=NexusPreferenceExplorationEvidence.Population();val recent=NexusPreferenceExplorationEvidence.Population()
        all.add(0.9);recent.add(0.9)
        assertNull(study.history(all,recent))
        repeat(99){all.add(0.65);recent.add(0.65)}
        val history=study.history(all,recent)!!
        assertEquals(100,history.cohorts)
        assertTrue(history.conservativeSurprise in 0.0..0.65)
        val nowImproved=NexusPreferenceExplorationEvidence.Population();repeat(100){nowImproved.add(0.0)}
        assertNull(study.history(all,nowImproved))
    }

    @Test fun genuineContrastRanksEqualAffordableOptionsButCannotAuthorizeDislikedOrCostlyWorks() {
        val contrast=study.contrast(query,rows)!!
        val candidate=NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(48,0.2),100,100)
        val baseline=choice.explorationValue(candidate,true)!!
        val informative=choice.explorationValue(candidate,true,contrast)!!
        assertTrue(informative>baseline)
        val history=NexusPreferenceExplorationEvidence.History(0.35,100,50)
        assertTrue(choice.explorationValue(candidate,true,contrast,history)!!>informative)
        assertEquals(baseline,choice.explorationValue(candidate,true,null,history)!!,0.0)
        assertNull(choice.explorationValue(candidate.copy(memberBytes=100000),true,contrast,history))
        assertNull(choice.explorationValue(candidate.copy(value=NexusDownloadPreferenceChoice.Value(0,1.0,true)),true,contrast,history))
        assertNull(choice.explorationValue(candidate.copy(value=NexusDownloadPreferenceChoice.Value(2,0.99)),true,contrast,history))
        // Individually familiar subject/creator does not establish a
        // contextual combination; real comparison evidence can justify it.
        assertNotNull(choice.explorationValue(candidate,false,contrast,history))
        assertNull(choice.explorationValue(candidate,false,null,history))
    }
}
