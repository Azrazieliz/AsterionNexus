package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusWritingStateFrontierTest {
    private fun claim(predicate:String,actor:String,scope:String="city",quoted:Boolean=false)=JSONObject()
        .put("commitment",if(quoted)"quoted"else "asserted").put("speaker",if(quoted)"narrator"else JSONObject.NULL)
        .put("atom",JSONObject().put("predicate",predicate).put("negative",false).put("scope",scope)
            .put("arguments",JSONArray(listOf(JSONObject().put("type","character").put("entity",actor),
                JSONObject().put("type","object").put("entity","map")))))
    private fun row(section:Int,vararg claims:JSONObject):JSONObject {
        val hash=NexusCorpusProtocol.digest("section $section")
        return JSONObject().put("literalSha256",hash).put("bytes",16L).put("narrativeObservation",JSONObject()
            .put("literalSha256",hash).put("parserProgramDigest","a".repeat(64)).put("canonicalWrite",false)
            .put("independentAcceptance",false).put("claims",JSONArray(claims.toList())))
    }
    @Test fun previousStateAndNewExplicitTransitionRemainSelectableAcrossUnrelatedSections(){
        val rows=listOf(row(1),row(2,claim("knows","Mira")),row(3,claim("knows","Mira",quoted=true)),row(4,claim("forgets","Mira")),
            row(5),row(6))
        val f=NexusWritingStateFrontier{16L shl 20}
        assertEquals(listOf(2),f.select(3,{rows[it-1]},setOf(1,3),16384))
        assertEquals(listOf(2,4),f.select(6,{rows[it-1]},setOf(1,6),16384))
        assertEquals(listOf(4),f.select(6,{rows[it-1]},setOf(1,2,6),16384))
        assertNull(NexusWritingStateFrontier.track("a".repeat(64),claim("knows","Mira",quoted=true)))
        assertNotEquals(NexusWritingStateFrontier.track("a".repeat(64),claim("knows","Mira")),
            NexusWritingStateFrontier.track("a".repeat(64),claim("knows","Mira","dream")))
    }
    @Test fun repetitiveLaterAssertionsDoNotEvictActualTransitionAndEarlierOpposition(){
        val rows=listOf(row(1),row(2,claim("forgets","Mira")),row(3,claim("discovers","Mira")),row(4,claim("knows","Mira")),
            row(5,claim("knows","Mira")),row(6,claim("knows","Mira")),row(7))
        val f=NexusWritingStateFrontier{16L shl 20}
        assertEquals(listOf(2,3,5,6),f.select(7,{rows[it-1]},setOf(1,7),16384))
    }
}
