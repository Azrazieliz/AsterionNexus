package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkCoherenceTest {
    private fun subject(id:String,state:String,bounds:List<Double>)=JSONObject()
        .put("identity",id).put("state",state).put("bounds",JSONArray(bounds))
    private fun observation(errors:Map<String,Double>,subjects:List<JSONObject> = emptyList(),parts:JSONArray=JSONArray(),resolution:List<Int> = listOf(10,10))=
        JSONObject().put("errors",JSONObject(errors)).put("subjectObservations",JSONArray(subjects)).put("parts",parts)
            .put("observedResolution",JSONArray(resolution)).put("appliedLinks",JSONArray()).put("ambiguous",JSONArray())
            .put("saturationBoundary",0.0).put("scales",JSONArray(listOf(.1,.2,.3)))
    private fun byte(vararg v:Int)=ByteArray(v.size){v[it].toByte()}
    @Test fun coverageAndHiddenColorsArePreservedInLinearLight(){
        val parent=byte(210,30,70,255);val a=byte(0,255,0,0);val b=byte(255,0,255,0)
        assertTrue(NexusArtworkCoherence.blend(a,parent,0,.5));assertTrue(NexusArtworkCoherence.blend(b,parent,0,.5))
        assertArrayEquals(byte(210,30,70,128),a);assertArrayEquals(a,b)
        assertTrue(NexusArtworkCoherence.blend(a,parent,0,1.0));assertArrayEquals(parent,a)
        val current=byte(90,120,190,255)
        NexusArtworkCoherence.blend(current,byte(255,3,200,0),0,.5)
        assertArrayEquals(byte(90,120,190,128),current)
        val black=byte(0,0,0,255);NexusArtworkCoherence.blend(black,byte(255,255,255,255),0,.5)
        assertArrayEquals(byte(188,188,188,255),black)
        val untouched=byte(255,70,33,0);val exact=untouched.copyOf()
        assertFalse(NexusArtworkCoherence.blend(untouched,parent,0,0.0));assertArrayEquals(exact,untouched)
    }
    @Test fun inclusiveObservedPartCoreUsesItsActualImageFootprint(){
        val parts=JSONArray().put(JSONObject().put("box",JSONArray(listOf(listOf(1,1),listOf(2,2)))))
            .put(JSONObject().put("box",JSONArray(listOf(listOf(3,1),listOf(3,2)))))
        val old=observation(mapOf("absent/0" to 0.0),parts=parts,resolution=listOf(4,4))
        val plan=NexusArtworkCoherence.plan(old,JSONObject().put("losses",JSONArray(listOf("absent/0"))),8,8)
        assertEquals(1,plan.regions.size);assertEquals(NexusArtworkCoherence.Bounds(2,2,6,6),plan.regions.single().core)
        assertEquals(2,plan.regions.single().fx)
        assertEquals(1.0,plan.weight(2,2),0.0);assertEquals(1.0,plan.weight(5,5),0.0)
        assertTrue(plan.weight(1,2)>0&&plan.weight(1,2)<1)
        assertEquals(0.0,plan.weight(6,2),0.0)
    }
    @Test fun anUnobservedOrOverlappingIdentityCannotBeRepairedByGuessing(){
        val a=subject("A","partially-visible-appearance-observed",listOf(0.0,0.0,.7,1.0))
        val b=subject("B","bounded-appearance-observed",listOf(.5,0.0,1.0,1.0))
        val old=observation(mapOf("identity/subject-0/visible-color-residual" to .1),listOf(a,b))
        val delta=JSONObject().put("losses",JSONArray(listOf("identity/unobserved/subject-0/visible-color-residual")))
        val plan=NexusArtworkCoherence.plan(old,delta,100,100)
        assertEquals(1,plan.regions.size);assertEquals(1.0,plan.weight(20,30),0.0);assertEquals(0.0,plan.weight(55,30),0.0)
        val ambiguous=observation(mapOf("identity/subject-0/visible-color-residual" to .1),listOf(subject("A","ambiguous-appearance",listOf(0.0,0.0,.7,1.0)),b))
        assertTrue(NexusArtworkCoherence.plan(ambiguous,delta,100,100).regions.isEmpty())
        val unknown=observation(mapOf("identity/subject-0/visible-color-residual" to .1),listOf(a,JSONObject().put("identity","B").put("state","unlocalized")))
        assertTrue(NexusArtworkCoherence.plan(unknown,delta,100,100).regions.isEmpty())
    }
    @Test fun disappearanceOfMeasuredIdentityCannotWinAndKnownSupportCanRecover(){
        val bounded=subject("A","bounded-appearance-observed",listOf(0.0,0.0,.5,1.0))
        val missing=subject("A","unresolved-raster-support",listOf(0.0,0.0,.5,1.0))
        val key="identity/subject-0/maxCenterDrift"
        val old=observation(mapOf(key to .1),listOf(bounded));val damaged=observation(emptyMap(),listOf(missing))
        val plan=NexusArtworkPlan()
        assertTrue(plan.compare(NexusArtworkPlan.Phase.IDENTITY_GEOMETRY,old,damaged))
        assertFalse(plan.compare(NexusArtworkPlan.Phase.IDENTITY_GEOMETRY,old,damaged,true))
        assertTrue(plan.preserveParent(NexusArtworkPlan.Phase.IDENTITY_GEOMETRY,old,damaged,true))
        val loss=NexusSceneGoals.changes(old,damaged,true)
        assertTrue(NexusArtworkCoherence.hardLosses(loss).contains("identity/unlocalized/subject-0"))
        val recovered=observation(mapOf(key to .11),listOf(bounded))
        assertTrue(NexusArtworkCoherence.repairDecision(old,damaged,recovered,NexusSceneGoals.changes(damaged,recovered,true)).getBoolean("prefer"))
        val regressed=observation(mapOf(key to .9),listOf(bounded))
        assertFalse(NexusArtworkCoherence.repairDecision(old,damaged,regressed,NexusSceneGoals.changes(damaged,regressed,true)).getBoolean("prefer"))
    }
    @Test fun actualPartialObservationRemainsPossibleInTheIdentityGeometryPhase(){
        val bounded=subject("A","bounded-appearance-observed",listOf(0.0,0.0,.5,1.0))
        val partial=subject("A","partially-visible-appearance-observed",listOf(0.0,0.0,.5,1.0))
        val old=observation(mapOf("identity/subject-0/maxCenterDrift" to .1,"shape/0" to .6),listOf(bounded))
        val next=observation(mapOf("identity/subject-0/visible-color-residual" to .1,"shape/0" to .1),listOf(partial))
        val plan=NexusArtworkPlan()
        assertTrue(NexusArtworkCoherence.lostIdentitySupport(old,next).isEmpty())
        assertFalse(plan.preserveParent(NexusArtworkPlan.Phase.IDENTITY_GEOMETRY,old,next,true))
        assertTrue(plan.preserveParent(NexusArtworkPlan.Phase.FINE_CONSTRUCTION,old,next,true))
    }
    @Test fun newProtocolIsFencedFromHistoricalAndInterruptedWork(){
        assertEquals(NexusArtworkCoherence.SCHEMA,NexusArtworkCoherence.select(true,null,null,false))
        assertEquals(NexusArtworkCoherence.LEGACY,NexusArtworkCoherence.select(true,null,null,true))
        assertEquals(NexusArtworkCoherence.LEGACY,NexusArtworkCoherence.select(true,JSONObject(),null,false))
        assertEquals(NexusArtworkCoherence.SCHEMA,NexusArtworkCoherence.select(true,null,NexusArtworkCoherence.SCHEMA,true))
        assertEquals(NexusArtworkCoherence.SCHEMA,NexusArtworkCoherence.select(true,JSONObject().put(NexusArtworkCoherence.FIELD,NexusArtworkCoherence.SCHEMA),null,false))
        assertEquals(NexusArtworkCoherence.LEGACY,NexusArtworkCoherence.select(false,null,null,false))
        assertThrows(IllegalArgumentException::class.java){NexusArtworkCoherence.select(true,JSONObject(),NexusArtworkCoherence.SCHEMA,true)}
    }
}
