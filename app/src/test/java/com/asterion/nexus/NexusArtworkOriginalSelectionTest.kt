package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkOriginalSelectionTest {
    private val selector=NexusArtworkOriginalSelection
    private val missing=NexusArtworkOriginalSelection.Relation.UNAVAILABLE
    private fun subject(id:String,distance:Double,support:String="source")=JSONObject()
        .put("identity",id).put("planDigest","plan/$id").put("stableChannels",4)
        .put("supportSha256",support).put("normalizedObservedDistance",distance)
    private fun identities(a:Double,b:Double)=JSONArray().put(subject("first",a)).put(subject("second",b))
    private fun physical(cell:Double,relation:Double,support:String="support")=JSONObject()
        .put("sourceFeatureKey","feature").put("supportSha256",support).put("levels",JSONArray().put(JSONObject()
            .put("scale",2).put("channels",4).put("observedBlocks",12).put("observedLinks",19)
            .put("cellResidual",cell).put("relationResidual",relation)))

    @Test fun oneCharacterCannotPayForAnotherCharactersDrift(){
        val parent=identities(.3,.4)
        val candidate=identities(.1,.45)
        val comparison=selector.identity(candidate,parent)
        assertEquals(NexusArtworkOriginalSelection.Relation.MIXED,comparison)
        assertNull(comparison.legacy)
        val gate=selector.admission(true,emptyList(),comparison,missing,selector.observedIdentity(parent),false)
        assertFalse(gate.allowed)
        assertEquals("measured-identity-regression",gate.reasons.single())
    }
    @Test fun runnerUpCanSurviveRejectedFrontRunner(){
        val parent=identities(.3,.4)
        val ranked=listOf(identities(.05,.5),identities(.25,.3),identities(.4,.5))
        val winner=ranked.firstOrNull{
            selector.admission(true,emptyList(),selector.identity(it,parent),missing,true,false).allowed
        }
        assertSame(ranked[1],winner)
        val held=ranked.filterIndexed{index,_->index!=1}.firstOrNull{
            selector.admission(true,emptyList(),selector.identity(it,parent),missing,true,false).allowed
        }?:parent
        assertSame(parent,held)
    }
    @Test fun comparisonsRequireMatchedEvidenceAndPreserveUnknown(){
        val parent=identities(.3,.4)
        val revision=JSONArray().put(subject("first",.1,"different")).put(subject("second",.3))
        val relation=selector.identity(revision,parent)
        assertEquals(NexusArtworkOriginalSelection.Relation.INCOMPARABLE,relation)
        assertFalse(selector.admission(true,emptyList(),relation,missing,true,false).allowed)
        assertEquals(missing,selector.identity(null,parent))
        assertFalse(selector.admission(true,emptyList(),missing,missing,true,false).allowed)
        assertTrue(selector.admission(true,emptyList(),missing,missing,false,false).allowed)
        assertEquals("unreviewed",selector.admission(true,emptyList(),missing,missing,false,false).wire().getString("artisticAcceptance"))
    }
    @Test fun localRelativeObservationCannotBeComparedAsAnAbsoluteColor(){
        fun observed(distance:Double,kind:String?,visible:Boolean=true):JSONArray{
            val row=subject("character",.3)
            val item=JSONObject().put("index",12).put("channel",3).put("confidence",.8)
                .put("support",1.0).put("distance",distance)
            if(kind!=null)item.put("observation",kind)
            row.put("localObservedAppearance",JSONObject().put("sourceCells",1)
                .put("cells",if(visible)JSONArray().put(item) else JSONArray()))
            return JSONArray().put(row)
        }
        val parent=observed(.4,"source-ring-contrast/1")
        assertEquals(NexusArtworkOriginalSelection.Relation.IMPROVED,
            selector.identity(observed(.2,"source-ring-contrast/1"),parent))
        assertEquals(NexusArtworkOriginalSelection.Relation.INCOMPARABLE,
            selector.identity(observed(.1,null),parent))
        assertEquals(NexusArtworkOriginalSelection.Relation.INCOMPARABLE,
            selector.identity(observed(.1,"source-ring-contrast/1",false),parent))
        val ordinal=observed(.4,"source-ordinal-bracket/1")
        assertEquals(NexusArtworkOriginalSelection.Relation.IMPROVED,
            selector.identity(observed(.2,"source-ordinal-bracket/1"),ordinal))
        assertEquals(NexusArtworkOriginalSelection.Relation.INCOMPARABLE,
            selector.identity(observed(.1,"source-ring-contrast/1"),ordinal))
        assertEquals(NexusArtworkOriginalSelection.Relation.INCOMPARABLE,
            selector.identity(observed(.1,null),ordinal))
        assertEquals(NexusArtworkOriginalSelection.Relation.INCOMPARABLE,
            selector.identity(observed(.1,"unknown"),observed(.4,"unknown")))
    }
    @Test fun physicalDetailTradeoffAndTechnicalLossRemainIndependent(){
        val parent=physical(.4,.6)
        assertTrue(selector.observedPhysical(parent))
        val coherent=selector.physical(physical(.3,.5),parent)
        val mixed=selector.physical(physical(.1,.7),parent)
        assertEquals(NexusArtworkOriginalSelection.Relation.IMPROVED,coherent)
        assertEquals(NexusArtworkOriginalSelection.Relation.MIXED,mixed)
        assertFalse(selector.admission(true,emptyList(),missing,mixed,false,true).allowed)
        assertFalse(selector.admission(true,emptyList(),missing,coherent,false,true,false).allowed)
        assertFalse(selector.admission(true,listOf("defect"),missing,coherent,false,true).allowed)
        assertTrue(selector.admission(true,emptyList(),missing,coherent,false,true).allowed)
        assertEquals(NexusArtworkOriginalSelection.Relation.INCOMPARABLE,selector.physical(physical(.1,.1,"unmatched"),parent))
    }
}
