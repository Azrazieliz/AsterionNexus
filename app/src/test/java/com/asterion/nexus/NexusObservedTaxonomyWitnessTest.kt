package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusObservedTaxonomyWitnessTest {
    private val source=JSONObject().put("sha256","a".repeat(64)).put("size",17)
    private val taxonomy=JSONObject().put("namespace","signed").put("revision","b".repeat(64))
    private fun row(family:String,subject:String,src:JSONObject=source)=JSONObject().put("family",family).put("scope","subject")
        .put("observation",JSONObject().put("family",family).put("subject",subject).put("source",src)
            .put("status","deferred-review").put("visibility","visible").put("applicability","applicable")
            .put("values",JSONArray().put("HC001")).put("support",JSONObject().put("mask",JSONArray().put(true)).put("probability",0.2)))
    private fun subjects(vararg rows:JSONObject)=JSONArray().put(JSONObject().put("subject","group").put("members",JSONArray()
        .put(JSONObject().put("characterization",JSONObject().put("subject","member").put("rows",JSONArray(rows.toList()))))))
    @Test fun exactScopedContextPreservesActualAbstention(){
        val group=subjects(row("HC","member"),row("HY","member"),row("HC","different"),row("HC","member",JSONObject().put("sha256","c".repeat(64))))
        val context=NexusObservedTaxonomyWitness.project("subject","HC",source,taxonomy,"grounded-interpretation",group,null)!!
        val observations=context.getJSONArray("nativeFamilyObservations");assertEquals(1,observations.length())
        val actual=observations.getJSONObject(0)
        assertEquals("deferred-review",actual.getString("status"));assertEquals("HC001",actual.getJSONArray("nativeValues").getString(0))
        assertFalse(actual.getBoolean("ownerConfirmedNativeValues"));assertFalse(context.getBoolean("newTermRecognitionEstablished"))
        assertFalse(actual.has("mask"));assertFalse(context.getBoolean("familyLocalSegmentationEstablished"))
        assertNull(NexusObservedTaxonomyWitness.project("subject","HC",source,taxonomy,"ambiguous-interpretation",group,null))
        val multi=JSONArray(group.toString()).put(group.getJSONObject(0));assertNull(NexusObservedTaxonomyWitness.project("subject","HC",source,taxonomy,"grounded-interpretation",multi,null))
    }
    @Test fun sourceGroupsAndKnownWorkLineageAreNotIndependent(){
        val a="a".repeat(64);val b="b".repeat(64)
        val x=NexusDepictionIndependence.Lineage(setOf("work"),setOf("creator"))
        val y=NexusDepictionIndependence.Lineage(setOf("work"),setOf("alias"))
        assertFalse(NexusObservedTaxonomyWitness.separate(a,x,a,null))
        assertFalse(NexusObservedTaxonomyWitness.separate(a,x,b,y))
        assertTrue(NexusObservedTaxonomyWitness.separate(a,x,b,null)) // proposal evidence, not independent authorship
    }
}
