package com.asterion.nexus

import org.junit.Test

class NexusSoundPulseTest {
    @Test fun epochRoundingAndSameSectionOnly(){
        val clock=NexusSoundPulse(16000,137,1,4,2,2048,512)
        val first=clock.span(0,0,false)
        check(first==NexusSoundPulse.Span(0,1408,null))
        check(clock.span(14015,0,false)==NexusSoundPulse.Span(2,1408,7007))
        check(clock.span(14015,0,true).reference==null)
        check(clock.span(14014,0,false)==NexusSoundPulse.Span(1,1,null))
        check(clock.span(28029,1,false).reference==null)
        check(runCatching{clock.span(28029,0,false)}.isFailure)
    }

    @Test fun noCrossingOrInventedObservationOnShortTails(){
        val clock=NexusSoundPulse(16000,137,1,4,2,2048,512)
        var at=0
        while(at<28029){
            val next=clock.span(at,0,false)
            check(next.count in 1..1408)
            next.reference?.let{check(it>=0&&it+next.count<=at&&next.count>=640)}
            at+=next.count
        }
        check(at==28029)
        check(runCatching{NexusSoundPulse(16000,120,4,1,2,2048,512)}.isFailure)
        check(runCatching{NexusSoundPulse(48000,120,4,4,2,2048,512)}.isFailure)
    }
}
