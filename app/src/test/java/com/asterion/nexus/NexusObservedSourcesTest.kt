package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusObservedSourcesTest {
    private fun edge(support:Any,opposing:Any,unknown:Any)=JSONObject()
        .put("terms",JSONArray(listOf("moon","inside","arch")))
        .put("support",support).put("opposing",opposing).put("unconfirmed",unknown)
    private fun graph(size:Int,row:JSONObject,active:Boolean)=JSONObject()
        .put("schema","asterion.observed-associations/"+(if(size<=24)1 else 2))
        .put("canonical",false).put("originals",JSONArray(List(size){it.toString(16).padStart(64,'0')}))
        .put("geometry",JSONObject().put("canonical",false)
            .put("active",if(active)JSONArray().put(row) else JSONArray())
            .put("unresolved",if(!active)JSONArray().put(row) else JSONArray()))
    private fun apply(graph:JSONObject):JSONObject{
        val scene=NexusSceneGoals.parse("Night\n@part moon eeeebb any\n@part arch ab4422 ring")
        NexusSceneGoals.compose(scene,JSONArray().put(JSONObject().put("relations",graph).put("revision","r")))
        return scene
    }

    @Test fun oneWordAndManyWordsPreserveMeasuredRelationships(){
        assertEquals(1,apply(graph(4,edge(7,0,8),true)).getJSONArray("links").length())
        val many=graph(73,edge(JSONArray("[1,1,0,1]"),JSONArray("[0,0,0,0]"),JSONArray("[0,0,1,0]")),true)
        val resolved=apply(many)
        assertEquals(1,resolved.getJSONArray("links").length())
        assertEquals(1,resolved.getJSONArray("knowledgeWitnesses").getJSONObject(0).getJSONArray("support").getInt(3))
        many.put("schema","asterion.observed-associations/1")
        assertTrue(runCatching{apply(many)}.isFailure)
    }

    @Test fun finalWordCanContradictAndPaddingCannotManufactureVotes(){
        val contrary=edge(JSONArray("[7,0]"),JSONArray("[0,1]"),JSONArray("[0,1]"))
        assertEquals(0,apply(graph(25,contrary,false)).getJSONArray("links").length())
        assertTrue(runCatching{apply(graph(25,contrary,true))}.isFailure)
        for(bits in listOf<Any>(7,JSONArray("[7]"),JSONArray("[7,2]"),JSONArray("[7,0,0]"),
            JSONArray().put(7).put("0"),JSONArray().put(7).put(0.0))){
            val row=edge(bits,JSONArray("[0,0]"),JSONArray("[0,0]"))
            assertTrue(runCatching{apply(graph(25,row,true))}.isFailure)
        }
        assertTrue(runCatching{apply(graph(5,edge(7,0,24),true))}.isFailure)
        assertTrue(runCatching{apply(graph(4,edge(7,0,1),true))}.isFailure)
    }

    @Test fun earlierRowsShareTheSameHeadroomAndPartialTextIsNeverAdmitted(){
        val room=512L shl 20
        fun grant(heap:Long=room,native:Long=room,work:Long=2_000_000_000L,storage:Long=room)=
            NexusWrittenStudyAllowance.budget(heap,native,work,room,room,storage)
        val meter=grant()
        repeat(73){meter.record("original$it",32768)}
        assertTrue(meter.ceiling()>8192)
        assertTrue(runCatching{meter.record("original72",1024)}.isFailure)
        assertTrue(runCatching{meter.record("large",meter.ceiling()+1)}.isFailure)
        assertEquals(0,grant(heap=65536).ceiling())
        assertEquals(0,grant(storage=0).ceiling())
        assertEquals(0,grant(work=0).ceiling())
        assertTrue(grant(native=room/8).ceiling()<grant().ceiling())
    }

    @Test fun shapeAndTextUseOneBudgetRatherThanTwoIndependentAllowances(){
        val room=512L shl 20
        val grant=NexusWrittenStudyAllowance.budget(room,room,2_000_000_000L,room,room,room)
        val before=grant.ceiling(mesh=true)
        assertTrue(before>grant.ceiling())
        grant.record("words",16543)
        val shape=grant.ceiling(mesh=true)
        assertTrue(shape<before-16543)
        grant.record("shape",shape,mesh=true)
        assertEquals(0,grant.ceiling())
        assertTrue(runCatching{grant.record("overflow",1,mesh=true)}.isFailure)
    }
}
