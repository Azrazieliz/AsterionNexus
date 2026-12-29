package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusOriginalVoiceRepairComparisonTest {
    private val repair=NexusOriginalVoiceRepairComparison
    private fun phrase(nonzero:Long,clipped:Long=0,frames:Int=100,fit:JSONObject?=null)=
        NexusOriginalVoiceRepairComparison.Phrase(180,frames,nonzero,clipped,fit)
    private fun fit(distance:Long,nll:Double,target:String="a".repeat(64),count:Int=4)=JSONObject()
        .put("policy","asterion.voice-acoustic-articulation-readback/1").put("targetDigest",target).put("observer","native-observer")
        .put("validAcousticFrames",count).put("targetPhones",3).put("frameStride",8).put("phoneEditDistance",distance)
        .put("ctcNll",nll).put("claimsIndependentIntelligibility",false).put("claimsIdentity",false)
    @Test fun ownEnvelopeAloneCannotReplaceUsableIncumbent(){
        val old=listOf(phrase(99))
        assertFalse(repair.compare(old,old,true).getBoolean("selected"))
        val bad=listOf(phrase(0))
        assertFalse(repair.compare(bad,old,false).getBoolean("selected"))
        assertTrue(repair.compare(bad,old,true).getBoolean("selected"))
    }
    @Test fun requireCommonClockAndEveryObservedPhrase(){
        val old=listOf(phrase(0),phrase(99))
        assertFalse(repair.compare(old,listOf(phrase(99),phrase(0)),true).getBoolean("selected"))
        assertFalse(repair.compare(old,listOf(phrase(99),phrase(99,frames=101)),true).getBoolean("selected"))
        assertFalse(repair.compare(old,listOf(phrase(99),phrase(99,clipped=1)),true).getBoolean("selected"))
        assertTrue(repair.compare(old,listOf(phrase(99),phrase(99)),true).getBoolean("selected"))
    }
    @Test fun nativeArticulationMustBeComparableAndNonregressive(){
        val old=listOf(phrase(99,fit=fit(2,1.0)),phrase(99,fit=fit(1,.5)))
        assertFalse(repair.compare(old,listOf(phrase(99,fit=fit(1,.5)),phrase(99)),true).getBoolean("selected"))
        assertFalse(repair.compare(old,listOf(phrase(99,fit=fit(1,.5,count=5)),phrase(99,fit=fit(1,.5))),true).getBoolean("selected"))
        assertFalse(repair.compare(old,listOf(phrase(99,fit=fit(1,.5)),phrase(99,fit=fit(2,.5))),true).getBoolean("selected"))
        assertTrue(repair.compare(old,listOf(phrase(99,fit=fit(1,.5)),phrase(99,fit=fit(1,.5))),true).getBoolean("selected"))
    }
    @Test fun distinctTeachingSourceNeverReusesHeldOutLiteralOrRecording(){
        fun h(v:Char)=v.toString().repeat(64)
        fun source(work:String,literal:Char,sha:Char,route:Char='a')=JSONObject().put("work",work).put("literalSha256",h(literal))
            .put("source",JSONObject().put("sha",h(sha))).put("route",h(route))
        val old=listOf(source("a",'b','c'))
        val novel=source("b",'d','e')
        assertTrue(repair.newSource(novel,old))
        assertFalse(repair.newSource(source("b",'b','e'),old))
        assertFalse(repair.newSource(source("b",'d','c'),old))
        assertFalse(repair.sourceAllowed(novel,h('d'),emptySet(),emptySet(),h('a')))
        assertFalse(repair.sourceAllowed(novel,h('f'),setOf(h('d')),emptySet(),h('a')))
        assertFalse(repair.sourceAllowed(novel,h('f'),emptySet(),setOf(h('e')),h('a')))
        assertFalse(repair.sourceAllowed(novel,h('f'),emptySet(),emptySet(),h('0')))
        assertTrue(repair.sourceAllowed(novel,h('f'),emptySet(),emptySet(),h('a')))
    }
}
