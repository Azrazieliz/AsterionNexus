package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationCausalRepairTest {
    private val repair=NexusAnimationCausalRepair
    private fun hash(x:Char)=x.toString().repeat(64)
    private fun terminal(shot:String,x:Char,frames:Int=2)=JSONObject()
        .put("schema","e04.causal-source-plane-cuts/1").put("shot",shot)
        .put("producer",hash('a')).put("layout",hash('b')).put("sha256",hash(x))
        .put("bytes",frames*256).put("frames",frames)
    private fun shot(id:String,x:Char,gaps:Int)=JSONObject().put("id",id).put("frames",24)
        .put("rgbaSha256",hash(x)).put("plateSha256",hash(x)).put("coverageGaps",gaps)
        .put("nativeConstructionDigest",hash('a'))
    private fun record(vararg shots:JSONObject)=JSONObject().put("exactTiming",true).put("frames",shots.size*24)
        .put("fps",24).put("layout",JSONObject().put("width",8)).put("knowledge",JSONArray())
        .put("identityReference",hash('a')).put("shotEvidence",JSONArray(shots.toList()))
    private fun row(r:JSONObject,i:Int)=r.getJSONArray("shotEvidence").getJSONObject(i)
    private fun copy(r:JSONObject)=JSONObject(r.toString())
    private fun two():JSONObject=record(shot("a",'a',0).put("terminalSourcePlane",terminal("a",'c')),
        shot("b",'b',2).put("precedingSourcePlaneSha256",hash('e')))
    private fun movie(x:Char)=JSONObject().put("format","quicktime-png-sowt/1").put("rate",48000)
        .put("channels",2).put("audioFrames",96000).put("pcmSha256",hash(x)).put("placements",JSONArray())

    @Test fun brokenExactEdgeRepairCanWinWithoutCoverageGain(){
        val old=two();val next=copy(old)
        row(next,1).put("precedingSourcePlaneSha256",hash('c')).put("rgbaSha256",hash('d')).put("plateSha256",hash('d'))
        assertEquals(NexusAnimationCausalRepair.Edge.MISMATCHED,repair.edge(row(old,0),row(old,1)))
        assertEquals(NexusAnimationCausalRepair.Edge.MATCHED,repair.edge(row(next,0),row(next,1)))
        assertTrue(repair.compare(old,next,1,setOf("b"),false,"causal-edge").getBoolean("selected"))
    }
    @Test fun oneFramePredecessorIsNotAClaimOfMissingMotion(){
        val old=two();row(old,0).put("terminalSourcePlane",terminal("a",'c',1));row(old,1).remove("precedingSourcePlaneSha256")
        assertEquals(NexusAnimationCausalRepair.Edge.UNMEASURED,repair.edge(row(old,0),row(old,1)))
        row(old,0).put("terminalSourcePlane",terminal("a",'c'))
        assertEquals(NexusAnimationCausalRepair.Edge.MISSING_INCOMING,repair.edge(row(old,0),row(old,1)))
    }
    @Test fun protectedDownstreamSourceAndAppearanceCannotBeInvalidated(){
        val old=two();row(old,1).put("terminalSourcePlane",terminal("b",'d')).put("terminalAppearanceHistory",JSONObject().put("proof","retained"))
        val third=shot("c",'c',0).put("precedingSourcePlaneSha256",hash('d'))
        val bigger=record(row(old,0),row(old,1),third)
        val next=copy(bigger)
        row(next,1).put("precedingSourcePlaneSha256",hash('c')).put("terminalSourcePlane",terminal("b",'f'))
        assertFalse(repair.compare(bigger,next,1,setOf("b","c"),false,"causal-edge").getBoolean("selected"))
        row(next,1).put("terminalSourcePlane",row(bigger,1).getJSONObject("terminalSourcePlane")).put("terminalAppearanceHistory",JSONObject().put("proof","changed"))
        assertFalse(repair.compare(bigger,next,1,setOf("b","c"),false,"causal-edge").getBoolean("selected"))
        row(next,1).put("terminalAppearanceHistory",row(bigger,1).getJSONObject("terminalAppearanceHistory"))
        assertTrue(repair.compare(bigger,next,1,setOf("b","c"),false,"causal-edge").getBoolean("selected"))
    }
    @Test fun soundAndCoverageCannotBeTradedForRepair(){
        val old=two().put("movie",movie('a'));val next=copy(old)
        row(next,1).put("precedingSourcePlaneSha256",hash('c'))
        next.put("movie",movie('b'))
        assertFalse(repair.compare(old,next,1,setOf("b"),true,"causal-edge").getBoolean("selected"))
        next.put("movie",movie('a'))
        row(next,1).put("coverageGaps",3)
        assertFalse(repair.compare(old,next,1,setOf("b"),true,"causal-edge").getBoolean("selected"))
        row(next,1).put("coverageGaps",2)
        assertTrue(repair.compare(old,next,1,setOf("b"),true,"causal-edge").getBoolean("selected"))
    }
    @Test fun cameraRetakeMustPreserveLearnedPlateAndClock(){
        val old=two();row(old,1).put("precedingSourcePlaneSha256",hash('c'))
        val next=copy(old);row(next,1).put("coverageGaps",0).put("rgbaSha256",hash('f'))
        assertTrue(repair.compare(old,next,1,setOf("b"),false,"coverage").getBoolean("selected"))
        row(next,1).put("plateSha256",hash('f'))
        assertFalse(repair.compare(old,next,1,setOf("b"),false,"coverage").getBoolean("selected"))
        row(next,1).put("plateSha256",hash('b'))
        next.put("fps",25)
        assertFalse(repair.compare(old,next,1,setOf("b"),false,"coverage").getBoolean("selected"))
    }
}
