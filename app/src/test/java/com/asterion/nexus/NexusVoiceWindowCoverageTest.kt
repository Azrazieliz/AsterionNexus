package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceWindowCoverageTest {
    @Test fun wholeSourceClockHasNoGapsAndRetainsPartialOriginalTail(){
        val frames=120123L
        var c=NexusVoiceWindowCoverage.Cursor(frames)
        val intervals=mutableListOf<NexusVoiceWindowCoverage.Span>()
        while(!c.complete){val next=checkNotNull(c.next());intervals+=next;c=c.advance(next)}
        assertEquals(listOf(0L,36000L,72000L,108000L),intervals.map{it.start})
        assertEquals(listOf(48000,48000,48000,12123),intervals.map{it.frames})
        assertEquals(frames,c.through);assertEquals(4L,c.expectedWindows);assertTrue(c.complete)
        assertFalse(c.body().getBoolean("claimsWholeTranscript"));assertFalse(c.body().getBoolean("independentTruth"))
    }
    @Test fun restartRetainsPendingActualWindowAndRejectsTamperedCoverage(){
        val c=NexusVoiceWindowCoverage.Cursor(100000L);val observed=c.advance(checkNotNull(c.next()))
        val reopened=NexusVoiceWindowCoverage.reopen(observed.body(),100000L)
        assertEquals(observed,reopened);assertEquals(36000L,reopened.next()!!.start)
        assertThrows(IllegalArgumentException::class.java){reopened.advance(NexusVoiceWindowCoverage.Span(72000,100000))}
        assertThrows(IllegalArgumentException::class.java){NexusVoiceWindowCoverage.reopen(observed.body().put("coveredThrough",100000),100000L)}
        assertThrows(IllegalArgumentException::class.java){NexusVoiceWindowCoverage.reopen(observed.body().put("independentTruth",true),100000L)}
    }
    @Test fun failedObservationAndInterruptedCheckpointCannotSkipOrRecomputeExactWindow(){
        val first=NexusVoiceWindowCoverage.Cursor(120123L)
        var persisted=first;val receipts=mutableSetOf<NexusVoiceWindowCoverage.Span>();var actualInvocations=0
        fun observe(span:NexusVoiceWindowCoverage.Span):Boolean{if(receipts.add(span))actualInvocations++;return true}
        val failed=NexusVoiceWindowCoverage.advance(first,3,{}, {false},{persisted=it})
        assertEquals(first,failed);assertEquals(first,persisted)
        assertThrows(IllegalStateException::class.java){NexusVoiceWindowCoverage.advance(first,2,{},::observe,{error("interrupted cursor write")})}
        assertEquals(1,actualInvocations);assertEquals(first,persisted)
        val resumed=NexusVoiceWindowCoverage.advance(persisted,2,{},::observe,{persisted=it})
        assertEquals(2,actualInvocations);assertEquals(2L,resumed.nextOrdinal);assertEquals(resumed,persisted)
        val completed=NexusVoiceWindowCoverage.advance(NexusVoiceWindowCoverage.reopen(persisted.body(),120123L),10,{},::observe,{persisted=it})
        assertEquals(4,actualInvocations);assertTrue(completed.complete);assertEquals(120123L,completed.through)
    }
    @Test fun exactShortAndBoundaryClocksDoNotInventAdditionalWindows(){
        for(frames in listOf(1L,47999L,48000L)){val c=NexusVoiceWindowCoverage.Cursor(frames);assertEquals(1L,c.expectedWindows);assertEquals(frames,c.next()!!.end);assertTrue(c.advance(c.next()!!).complete)}
        assertEquals(2L,NexusVoiceWindowCoverage.windows(48001));assertEquals(2L,NexusVoiceWindowCoverage.windows(84000));assertEquals(3L,NexusVoiceWindowCoverage.windows(84001))
        val huge=Long.MAX_VALUE;val c=NexusVoiceWindowCoverage.Cursor(huge,NexusVoiceWindowCoverage.windows(huge)-1)
        assertEquals(huge,c.next()!!.end);assertTrue(c.advance(c.next()!!).complete)
    }
}
