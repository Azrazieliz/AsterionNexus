package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusWritingSemanticRecallTest {
    private val parser="a".repeat(64)
    private fun entity(name:String,type:String)=JSONObject().put("entity",name).put("type",type)
    private fun claim(predicate:String,left:JSONObject,right:JSONObject,negative:Boolean=false,commitment:String="asserted",speaker:String?=null):JSONObject{
        val atom=JSONObject().put("predicate",predicate).put("scope","scene").put("negative",negative).put("arguments",JSONArray(listOf(left,right)))
        return JSONObject().put("atom",atom).put("commitment",commitment).put("speaker",speaker?:JSONObject.NULL).put("span",JSONArray(listOf(0,3))).put("spanSha256","b".repeat(64))
    }
    private fun source(section:Int,vararg claims:JSONObject,parserPin:String=parser,literalPin:String="c".repeat(64)):NexusWritingSemanticRecall.Source{
        return NexusWritingSemanticRecall.Source(section,literalPin,JSONObject().put("schema","asterion.writing-narrative-observation/1")
            .put("literalSha256",literalPin).put("parserProgramDigest",parserPin).put("independentAcceptance",false).put("canonicalWrite",false).put("claims",JSONArray(claims.toList())))
    }
    private fun passage(section:Int,text:String)=NexusWritingMemory.Passage(section,"c".repeat(64),text.toByteArray().size.toLong(),NexusWritingMemory.profile(text))
    @Test fun acquiredTypedGraphRetrievesOlderUnlexicalizedRelationshipsAcrossScopes(){
        val a=entity("旅人A","person");val b=entity("B","person");val map=entity("地図","object");val key=entity("key","object")
        val preceding=source(7,claim("seeks",a,key));val older=source(2,claim("delivers",b,map))
        val bridge=source(3,claim("owns",a,map));val wrongType=source(5,claim("surrounded",entity("旅人A","place"),entity("wall","object")))
        val wrongParser=source(6,claim("seeks",a,key,true),parserPin="d".repeat(64))
        val query=NexusWritingMemory.profile("find the key")
        val evidence=NexusWritingSemanticRecall.evidence(query,preceding,null,listOf(older,bridge,wrongType,wrongParser),1_000_000L)
        assertEquals(setOf(2,3),evidence.keys)
        assertTrue(evidence.getValue(3).values.single()>evidence.getValue(2).values.single())
        val passages=listOf(passage(2,"An agreement was made."),passage(3,"The promise remained."),passage(4,"The key shone."),passage(5,"A wall stood."))
        assertEquals(listOf(4),NexusWritingMemory.select(query,passages,1000).map{it.section})
        assertEquals(listOf(2,3,4),NexusWritingMemory.select(query,passages,1000,evidence).map{it.section})
        // Metadata of a large bridge can locate an older eligible passage;
        // the bridge itself need not be supplied to the continuation.
        assertEquals(listOf(2,4),NexusWritingMemory.select(query,passages.filter{it.section!=3},1000,evidence).map{it.section})
    }
    @Test fun distinctPolaritySpeakerAndTypedParserPinsRemainProvisional(){
        val a=entity("A","person");val map=entity("key","object")
        val positive=claim("owns",a,map);val negative=claim("owns",a,map,true);val quote=claim("owns",a,map,false,"quoted","B")
        val prior=source(6,positive);val query=NexusWritingMemory.profile("key")
        val valid=source(2,negative);val attributed=source(3,quote);val duplicate=source(4,positive)
        val forged=source(5,negative).copy(literalSha="f".repeat(64))
        val evidence=NexusWritingSemanticRecall.evidence(query,prior,null,listOf(valid,attributed,duplicate,forged),1_000_000L)
        assertEquals(setOf(2,3),evidence.keys)
        assertNotEquals(evidence.getValue(2).keys,evidence.getValue(3).keys)
        assertTrue(NexusWritingSemanticRecall.evidence(query,prior,null,listOf(valid,attributed),1).isEmpty())
    }
    @Test fun trajectoryRecallsEarlierScopedStatesEvenWithoutEntityOrLexicalEdges(){
        val a=JSONObject().put("literal",7).put("type","quantity")
        val b=JSONObject().put("literal","green").put("type","color")
        val prior=source(8,claim("signal",a,b))
        val earlierClaim=claim("signal",a,b,true,"quoted","Observer")
        earlierClaim.getJSONObject("atom").put("scope","opening")
        val earlier=source(2,earlierClaim)
        val unrelated=source(3,claim("signal",JSONObject().put("literal",8).put("type","quantity"),b,true))
        val query=NexusWritingMemory.profile("return to the harbour")
        assertTrue(NexusWritingSemanticRecall.evidence(query,prior,null,listOf(earlier,unrelated),1_000_000L).isEmpty())
        val evidence=NexusWritingSemanticRecall.evidence(query,prior,null,listOf(earlier,unrelated),1_000_000L,trajectoryAware=true)
        assertEquals(setOf(2),evidence.keys)
        assertTrue(evidence.getValue(2).values.single()>1.0)
    }

    @Test fun openRelationRecallDoesNotBridgeUnrelatedPropositionsInTheSamePassage(){
        val a=entity("traveller","new-type");val b=entity("relic","new-type")
        val unrelated=entity("lake","new-type")
        val prior=source(7,claim("unfamiliar-ritual",a,b))
        val joined=source(4,claim("ritual-dependency",b,entity("seal","new-type")),
            claim("irrelevant-thread",unrelated,entity("boat","new-type")))
        val connected=source(2,claim("unknown-relation",entity("seal","new-type"),entity("door","new-type")))
        val falseBridge=source(3,claim("unrelated-relation",unrelated,entity("bird","new-type")))
        val otherScope=claim("other-scope",a,entity("different","new-type")).apply{getJSONObject("atom").put("scope","dream")}
        val query=NexusWritingMemory.profile("continue")
        val evidence=NexusWritingSemanticRecall.evidence(query,prior,null,listOf(connected,falseBridge,joined,source(5,otherScope)),1_000_000L,
            trajectoryAware=true,perspectiveAware=true,relationalAware=true)
        assertEquals(setOf(2,4),evidence.keys)
        assertEquals(1,evidence.getValue(4).size)
        assertTrue(evidence.getValue(4).values.single()>evidence.getValue(2).values.single())
    }

    @Test fun largeManuscriptRetainsExactDirectEvidenceWhenWholeGraphCannotFit(){
        val a=entity("A","person");val key=entity("key","object")
        val prior=source(501,claim("seeks",a,key))
        val earlier=(2..500).asSequence().map{section->
            if(section==500)source(section,claim("owns",a,entity("elusive-relic","object")))
            else source(section,claim("unrelated",entity("person-$section","person"),entity("object-$section","object")))
        }.asIterable()
        val result=NexusWritingSemanticRecall.evidence(NexusWritingMemory.profile("return"),prior,null,earlier,
            12_288L,trajectoryAware=true,perspectiveAware=true,relationalAware=true)
        assertEquals(setOf(500),result.keys)
        assertEquals(1,result.getValue(500).size)
    }
}
