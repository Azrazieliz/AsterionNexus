package com.asterion.videoflow

import org.junit.Assert.*
import org.junit.Test

class VideoFailureTransitionTest {
    @Test fun onlyTransientAttemptsReceiveTheExistingBoundedCooldown(){
        fun run(prior:Int)=VideoFailurePolicy.transition("connection timed out",prior,100L)
        assertEquals(VideoFailurePolicy.Transition("retry_wait",1,20_100L),run(0))
        assertEquals(VideoFailurePolicy.Transition("retry_wait",2,40_100L),run(1))
        assertEquals(VideoFailurePolicy.Transition("error",3,0L),run(2))
        assertEquals(VideoFailurePolicy.Transition("error",Int.MAX_VALUE,0L),run(Int.MAX_VALUE))
    }

    @Test fun waitingForRateLimitIsNotFailureAndAuthorizationNeverRetries(){
        assertEquals(VideoFailurePolicy.Transition("retry_wait",1,600_100L),
            VideoFailurePolicy.transition("HTTP 429",0,100L))
        for(status in listOf("HTTP 401","HTTP 403","HTTP 404","unsupported URL")){
            assertEquals(VideoFailurePolicy.Transition("error",1,0L),
                VideoFailurePolicy.transition(status,0,100L))
        }
    }

    @Test fun unverifiedOriginalIsHeldNotRetried(){
        assertEquals(VideoFailurePolicy.Transition("full_only_hold",1,0L),
            VideoFailurePolicy.transition("not a complete original",1,100L,hold=true))
    }
}
