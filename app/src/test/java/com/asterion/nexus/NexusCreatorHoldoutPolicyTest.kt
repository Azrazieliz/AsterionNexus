package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCreatorHoldoutPolicyTest {
    @Test fun missingIndependentSourceCannotRedirectAnExactOrExhaustedCourse(){
        for(exact in listOf(false,true))for(exhausted in listOf(false,true))for(remaining in listOf(false,true))for(hasSource in listOf(false,true)){
            assertEquals(!exact&&!exhausted&&remaining&&hasSource,NexusCreatorHoldoutPolicy.continueOtherSources(exact,exhausted,remaining,hasSource))
        }
    }
}
