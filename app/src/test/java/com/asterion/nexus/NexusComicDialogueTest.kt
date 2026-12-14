package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusComicDialogueTest {
    private val rows=listOf(
        NexusComicDialogue.Block("west lower",0,80,40,99),
        NexusComicDialogue.Block("east upper",80,3,120,23),
        NexusComicDialogue.Block("west upper",0,1,40,19),
        NexusComicDialogue.Block("east lower",80,77,120,98))

    @Test fun horizontalTiersFollowTheVolumeLanguageNotTheDetectorOrBackgroundOrder() {
        fun order(language:String)=NexusComicDialogue.plan(rows,language,{false}){_,_,_,_,_->false}.keys
        assertEquals(listOf("east upper","west upper","east lower","west lower"),order("ja"))
        assertEquals(listOf("west upper","east upper","west lower","east lower"),order("ko"))
    }

    @Test fun aContinuousVerticalPanelGutterWinsOverAnEmptyGapBetweenWords(){
        val plan=NexusComicDialogue.plan(rows,"ja",{false}){x,start,end,from,to->
            NexusComicDialogue.gutter(x,start,end,from,to){px,_->if(px in 40 until 80)-1 else 0xff666666.toInt()}
        }
        assertEquals(listOf("east upper","east lower","west upper","west lower"),plan.keys)
        assertEquals(1,plan.gutters)
        assertTrue(runCatching{NexusComicDialogue.plan(rows,"ja",{true}){_,_,_,_,_->false}}.isFailure)
    }

    @Test fun aChangedCaptionCannotInheritAnEarlierOwnerPermutation(){
        val a="a".repeat(64);val b="b".repeat(64);val c="c".repeat(64)
        val owner=NexusComicDialogue.Choice(26L,listOf(b,a))
        val unchanged=NexusComicDialogue.Plan(listOf(a,b),1).withOwner(owner)
        assertEquals(listOf(b,a),unchanged.keys)
        assertEquals("owner",unchanged.receipt().getString("order"))
        val changed=NexusComicDialogue.Plan(listOf(c,b),2).withOwner(owner)
        assertEquals(listOf(c,b),changed.keys)
        assertEquals("changed_regions",changed.receipt().getString("order"))
        assertTrue(runCatching{NexusComicDialogue.Choice(28L,listOf(a,a))}.isFailure)
    }

    @Test fun unresolvedWordsRemainInTheSameDialogueAsReplacedWords(){
        val a="a".repeat(64);val b="b".repeat(64)
        fun entry(id:String)=JSONObject().put("source",id).put("dialogue_key",id)
        val receipt=JSONObject().put("source_language","ko").put("width",100).put("height",100)
            .put("replaced",JSONArray().put(entry(b))).put("unresolved",JSONArray().put(entry(a)))
            .put("dialogue_order",NexusComicDialogue.Plan(listOf(a,b),0).receipt())
        assertEquals(listOf(a,b),NexusComicReviewPolicy.entries(receipt).map{it.dialogueKey})
        receipt.getJSONObject("dialogue_order").put("keys",JSONArray(listOf(a,a)))
        assertTrue(runCatching{NexusComicReviewPolicy.entries(receipt)}.isFailure)
        receipt.getJSONObject("dialogue_order").put("keys",JSONArray(listOf(a)))
        assertTrue(runCatching{NexusComicReviewPolicy.entries(receipt)}.isFailure)
    }
}
