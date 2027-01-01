package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusRatingKeepBindingTest {
    private val sha="a".repeat(64)
    private val md5="b".repeat(32)
    private val stamp=1720300000000L

    @Test fun preShaManualKeepSurvivesOnlyTheIdenticalVerifiedRevision(){
        val oldKey=checkNotNull(NexusRatingKeepBinding.cloudKey("owner:scope",7,2000,stamp,md5))
        val oldWitness=NexusCorpusProtocol.digest(JSONObject().put("key",oldKey).put("score",-75).put("manualAt",stamp))
        val promoted=NexusRatingKeepBinding.explicit(sha,"owner:scope",7,2000,stamp,md5,-75,stamp)
        assertTrue(NexusRatingKeepBinding.Proof(oldKey,oldWitness) in promoted)
        assertEquals(2,promoted.size)
        assertFalse(promoted.any{it.key==oldKey&&it.witness!=oldWitness})
        for(changed in listOf(
            NexusRatingKeepBinding.explicit(sha,"owner:scope",8,2000,stamp,md5,-75,stamp),
            NexusRatingKeepBinding.explicit(sha,"owner:scope",7,2000,stamp+1,md5,-75,stamp),
            NexusRatingKeepBinding.explicit(sha,"owner:scope",7,2000,stamp,md5,-75,stamp+1),
            NexusRatingKeepBinding.explicit(sha,"owner:scope",7,2000,stamp,md5,-76,stamp)
        ))assertFalse(NexusRatingKeepBinding.Proof(oldKey,oldWitness) in changed)
    }

    @Test fun signedNeutralAndAutomaticThresholdRemainIndependentOfKeep(){
        for(score in listOf(-100,-50,0,100)){
            assertNotNull(NexusRatingKeepBinding.manual("sha:"+sha,score,stamp))
        }
        assertTrue(PersonalRating.automaticallyLow(-100))
        assertTrue(PersonalRating.automaticallyLow(-51))
        assertFalse(PersonalRating.automaticallyLow(-50))
        assertFalse(PersonalRating.automaticallyLow(0))
        assertFalse(PersonalRating.automaticallyLow(100))
        assertTrue(NexusRatingKeepBinding.explicit(sha,"owner",1,100,stamp,md5,PersonalRating.UNRATED,stamp).isEmpty())
    }
}
