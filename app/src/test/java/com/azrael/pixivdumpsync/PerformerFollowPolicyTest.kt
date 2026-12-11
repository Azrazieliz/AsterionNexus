package com.azrael.pixivdumpsync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformerFollowPolicyTest {
    @Test fun exactQuerySourceProviderAndOrderedPhraseAreIndependentRequirements(){
        val source="https://www.pornhub.com/model/jane-may-example"
        val watch=NameWatch(1L,"jane may example",source,true,0L,null)
        val evidence=SavedSearchHit("jane may example","Long original recording",
            "https://www.pornhub.com/view_video.php?viewkey=ph12345",
            "Verified profile: "+source,350,false,1L)
        fun visible(hit:SavedSearchHit)=PerformerFollowPolicy.visibleEvidence(watch,hit,true)
        assertTrue(visible(evidence))
        assertFalse(visible(evidence.copy(query="Other Person")))
        assertFalse(visible(evidence.copy(url="https://watchporn.to/videos/elsewhere")))
        assertFalse(visible(evidence.copy(source="Verified profile: "+source+"/")))
        assertFalse(visible(evidence.copy(title="Official trailer")))
        assertFalse(PerformerFollowPolicy.visibleEvidence(watch,evidence,false))
        val candidate=evidence.copy(source="Name match",title="Jane May Example recording")
        assertFalse(visible(candidate))
        assertTrue(PerformerFollowPolicy.visibleEvidence(watch,candidate,false))
        assertFalse(PerformerFollowPolicy.visibleEvidence(watch,candidate.copy(
            title="May Example with Jane"),false))
    }
    @Test fun genuineTwoWordNameCanBeSelectedWithoutProviderProfile() {
        assertTrue(PerformerFollowPolicy.permittedName("Tina Kitsune"))
        assertTrue(PerformerFollowPolicy.permittedName("Tina   Kitsune"))
        assertTrue(PerformerFollowPolicy.permittedName("Yoruichi Shihouin"))
    }
    @Test fun shortAmbiguousOrGenericInputIsNotAConfirmedIdentity() {
        assertFalse(PerformerFollowPolicy.permittedName("JJ"))
        assertFalse(PerformerFollowPolicy.permittedName("x"))
        assertFalse(PerformerFollowPolicy.permittedName("model"))
        assertFalse(PerformerFollowPolicy.permittedName("girls"))
        assertFalse(PerformerFollowPolicy.permittedName("https://example.com/model"))
    }
    @Test fun verifiedProfileDoesNotRequireNameRepeatedInEverySceneTitle() {
        assertTrue(PerformerFollowPolicy.visibleVideoTitle(
            "eva Elfie","Selected episode without an actor name",true))
        assertTrue(PerformerFollowPolicy.visibleVideoTitle(
            "eva Elfie","Eva Elfie selected scene",false))
        assertFalse(PerformerFollowPolicy.visibleVideoTitle(
            "eva Elfie","Eva and Elfie different people",false))
        assertFalse(PerformerFollowPolicy.visibleVideoTitle(
            "bella Alice","Barbara Bella and Alice Marshall",false))
    }

}
