package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceBalanceTest{
    @Test fun measuredVoiceActivityDoesNotChangeVocalOrSilentAccompaniment(){
        val balance=NexusVoiceBalance(48_000)
        assertEquals(1.0,balance.accompaniment(0.0,0.0),0.0)
        var gain=1.0
        repeat(24_000){gain=balance.accompaniment(0.25,-0.25)}
        assertTrue(gain in 0.55..0.8)
        val firstRelease=balance.accompaniment(0.0,0.0)
        assertTrue(firstRelease>gain&&firstRelease<1.0)
        repeat(96_000){gain=balance.accompaniment(0.0,0.0)}
        assertTrue(gain>0.99)
    }
    @Test fun continuousEnvelopeIsIndependentOfDeliveryBlockCuts(){
        val values=(0 until 60_000).map{if(it in 10_000..37_000)0.3 else 0.0}
        val a=NexusVoiceBalance(48_000);val b=NexusVoiceBalance(48_000)
        val full=values.map{a.accompaniment(it,it)}
        val split=values.chunked(4096).flatMap{block->block.map{b.accompaniment(it,it)}}
        assertEquals(full,split)
    }
}
