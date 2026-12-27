package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkSpecialistCandidatesTest {
    private val roster=setOf("fine-a","fine-b","global-c")
    private val seedA="a".repeat(64)
    private val seedB="b".repeat(64)
    private val shaA="c".repeat(64)
    private val shaB="d".repeat(64)
    private fun native(active:Set<String>,declared:Set<String> = roster)=JSONObject()
        .put("schema","asterion.explicit-specialist-route/1")
        .put("declared",JSONArray(declared.sorted())).put("active",JSONArray(active.sorted()))
        .put("totalParameterElements",100L).put("activeParameterElements",70L).put("omittedParameterElements",30L)
        .put("totalNodes",10L).put("activeNodes",7L).put("omittedNodes",3L).put("competenceVerified",false)
    @Test fun exploresOnlyExistingSlotsAndPreservesExplicitRoutes(){
        val plan=NexusArtworkSpecialistCandidates.Plan(roster,3,0,null,null)
        assertEquals(roster,plan.active(0))
        assertEquals(roster-"fine-a",plan.active(1))
        assertEquals(roster-"fine-b",plan.active(2))
        assertThrows(IllegalArgumentException::class.java){plan.active(3)}
        val explicit=NexusArtworkSpecialistCandidates.Plan(roster,5,4,emptySet(),null)
        assertTrue((0 until 5).all{explicit.active(it)==emptySet<String>()})
        assertNull(NexusArtworkSpecialistCandidates.Plan(roster,1,0,null,null).active(0))
        assertNull(NexusArtworkSpecialistCandidates.Plan(emptySet(),3,0,null,null).active(2))
        // Legacy explicit routing still passes exactly the requested set.
        assertEquals(setOf("old-flow-only"),NexusArtworkSpecialistCandidates.Plan(roster,3,0,setOf("old-flow-only"),null).active(1))
    }
    @Test fun actuallyMeasuredWinnerIsIncumbentAndCanCompareFullRoute(){
        val first=NexusArtworkSpecialistCandidates.Plan(roster,3,0,null,null).candidate(1,seedA)
        first.observe(native(roster-"fine-a",roster+"field-only"));first.observe(native(roster-"fine-a"))
        val parent=first.materialize(shaA)
        assertEquals(2L,parent.actualNativeFlowReceipts)
        val next=NexusArtworkSpecialistCandidates.Plan(roster,3,1,null,parent)
        assertEquals(roster-"fine-a",next.active(0));assertEquals(roster,next.active(1))
        val challenger=next.candidate(2,seedB)
        assertThrows(IllegalArgumentException::class.java){challenger.observe(native(roster))}
        challenger.observe(native(checkNotNull(next.active(2))))
        val other=challenger.materialize(shaB)
        assertEquals(parent,NexusArtworkSpecialistCandidates.retained(parent,other,false,seedA,shaA))
        assertEquals(other,NexusArtworkSpecialistCandidates.retained(parent,other,true,seedB,shaB))
        assertThrows(IllegalArgumentException::class.java){NexusArtworkSpecialistCandidates.retained(parent,other,true,seedB,shaA)}
    }
    @Test fun aPlannedRouteWithoutAnyFlowCannotBecomeAConfirmedRoute(){
        val plan=NexusArtworkSpecialistCandidates.Plan(roster,3,0,null,null)
        val analytic=plan.candidate(2,seedA).materialize(shaA)
        assertNull(analytic.active);assertEquals(0L,analytic.actualNativeFlowReceipts)
        assertEquals(roster,NexusArtworkSpecialistCandidates.Plan(roster,3,2,null,analytic).active(0))
        val invalid=plan.candidate(0,seedA)
        assertThrows(IllegalArgumentException::class.java){invalid.observe(native(roster).put("omittedParameterElements",31))}
        assertThrows(IllegalArgumentException::class.java){invalid.observe(native(roster).put("active",JSONArray(listOf("fine-a","fine-a","global-c"))))}
    }
    @Test fun acquiredCoarseFineHierarchyCanRunTogetherWithoutFullNonresidentBank(){
        val hierarchy=setOf("artwork-scene-grid","artwork-coarse-velocity","artwork-fine-velocity")
        val actual=hierarchy+"very-large-official-specialist"
        val heads=JSONObject().also{h->listOf("flow","flow-source").forEach{h.put(it,JSONObject().put("totalParameterElements",10_000L).put("baseParameterElements",200L))}}
        fun resources(resident:Long,peak:Long,writes:Long)=JSONObject().put("residentBytes",resident).put("recordPeakBytes",peak).put("oneFieldWriteBytes",writes).put("includesAllContextPages",false)
        val group=JSONObject().put("schema","asterion.artwork-acquired-scene-hierarchy-route/1").put("identities",JSONArray(hierarchy.sorted()))
            .put("scratchStorageGrantBytes",20_000L).put("scratchWriteGrantBytes",100_000L).put("measuredDeviceExecution",false).put("competenceVerified",false)
            .put("heads",JSONObject().also{h->listOf("flow","flow-source").forEach{h.put(it,JSONObject().put("activeParameterElements",300L).put("activeNodes",60L)
                .put("baseResources",resources(3000L,1000L,5000L)).put("composedResources",resources(4000L,2000L,6000L)))}})
        val spec=JSONObject().put("schema","asterion.artwork-specialist-catalog/1").put("shared",JSONArray(actual.sorted())).put("heads",heads)
            .put("availableWorkingBytes",1000L).put("competenceVerified",false).put("hierarchy",group)
        val catalog=NexusArtworkSpecialistCandidates.Catalog.native(spec)
        assertFalse(catalog.preferFull);assertEquals(hierarchy,catalog.hierarchy)
        val plan=NexusArtworkSpecialistCandidates.Plan(catalog.roster,3,0,null,null,catalog.preferFull,catalog.hierarchy)
        assertEquals(hierarchy,plan.active(0));assertEquals(emptySet<String>(),plan.active(1));assertEquals(setOf("very-large-official-specialist"),plan.active(2))
        val unavailable=JSONObject(spec.toString());unavailable.getJSONObject("hierarchy").put("scratchStorageGrantBytes",100L)
        assertTrue(NexusArtworkSpecialistCandidates.Catalog.native(unavailable).hierarchy.isEmpty())
        assertEquals(hierarchy,NexusArtworkSpecialistCandidates.Catalog.native(NexusArtworkSpecialistCandidates.Catalog.retained(unavailable,spec)).hierarchy)
        val explicit=NexusArtworkSpecialistCandidates.Plan(actual,3,0,setOf("artwork-fine-velocity"),null,false,hierarchy)
        assertEquals(setOf("artwork-fine-velocity"),explicit.active(0))
    }
    @Test fun nonresidentBankExploresActualComponentsInsteadOfFullBank(){
        val spec=JSONObject().put("schema","asterion.artwork-specialist-catalog/1")
            .put("shared",JSONArray(roster.sorted())).put("competenceVerified",false)
            .put("availableWorkingBytes",1000L).put("heads",JSONObject().also { heads->
                listOf("flow","flow-source").forEach{heads.put(it,JSONObject().put("totalParameterElements",1000L).put("baseParameterElements",100L))}
            })
        val catalog=NexusArtworkSpecialistCandidates.Catalog.native(spec)
        assertFalse(catalog.preferFull)
        val current=JSONObject(spec.toString()).put("availableWorkingBytes",100000L)
        assertTrue(NexusArtworkSpecialistCandidates.Catalog.native(current).preferFull)
        val retained=NexusArtworkSpecialistCandidates.Catalog.retained(current,spec)
        assertFalse(NexusArtworkSpecialistCandidates.Catalog.native(retained).preferFull)
        val changed=JSONObject(current.toString())
        changed.getJSONObject("heads").getJSONObject("flow").put("totalParameterElements",1001L)
        assertThrows(IllegalArgumentException::class.java){NexusArtworkSpecialistCandidates.Catalog.retained(changed,spec)}
        val plan=NexusArtworkSpecialistCandidates.Plan(catalog.roster,3,1,null,null,catalog.preferFull)
        assertEquals(1,plan.active(0)!!.size)
        assertEquals(emptySet<String>(),plan.active(1))
        assertEquals(1,plan.active(2)!!.size)
        assertNotEquals(plan.active(0),plan.active(2))
        val candidate=plan.candidate(2,seedA)
        candidate.observe(native(plan.active(2)!!))
        val materialized=candidate.materialize(shaA)
        val reopened=NexusArtworkSpecialistCandidates.Winner.reopen(materialized.receipt())
        assertEquals(materialized.active,reopened.active)
        assertEquals(materialized.rasterSha256,reopened.rasterSha256)
        assertEquals(materialized.actualNativeFlowReceipts,reopened.actualNativeFlowReceipts)
        val next=NexusArtworkSpecialistCandidates.Plan(roster,3,2,null,reopened,false)
        assertEquals(reopened.active,next.active(0))
    }
}
