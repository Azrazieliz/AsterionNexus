package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorReviewTest {
    private val form=NexusReviewQuestionnaire("E09",true)
    private val fields=mapOf("family" to "stone","request" to "study these alcoves","brief" to "alcoves",
        "consumerRequest" to "draw an atrium","consumerBrief" to "atrium","width" to "2048","height" to "1024",
        "after" to "atrium.png","study0" to "north.png","study1" to "east.png","study2" to "west.png")
    private fun decode(f:Map<String,String>)=NexusCreatorReview.row(form.encode("Unfamiliar composition",f))
    private fun linked(kind:String)=form.encode(NexusCreatorReview.PROPOSAL_MODE,mapOf(
        "family" to "stone","request" to "derive the $kind relation","brief" to "stone $kind","kind" to kind,
        "proposalAnchor" to "atrium.png","literalPath" to "zone","literal" to "arch",
        "path" to "span/min","operator" to "less","other" to "span/max"))
    @Test fun packetIsPartOfTheExactStudyNotSevenNewFamilies(){
        val study=form.encode("Unfamiliar composition",fields)
        val checks=NexusCreatorReview.kinds.map(::linked)
        val old=NexusCreatorReview.prepare(listOf(study)).single().first
        assertFalse(old.has(NexusCreatorReview.PACKET))
        val (row,media)=NexusCreatorReview.prepare(checks.reversed()+listOf(study)).single()
        assertEquals(study.drop(7),media)
        val packet=row.getJSONArray(NexusCreatorReview.PACKET)
        assertEquals(7,packet.length())
        for((i,kind) in NexusCreatorReview.kinds.withIndex()){
            val task=packet.getJSONObject(i)
            assertEquals(kind,task.getJSONObject("case").getString("argument"))
            assertFalse(task.getJSONObject("case").has("target"))
            assertEquals("arch",task.getJSONArray("target").getJSONObject(0).getString("literal"))
            assertEquals("less",task.getJSONArray("target").getJSONObject(1).getString("operator"))
        }
        val rows=JSONArray().put(row.put("study",JSONObject()))
        NexusCreatorReview.protect(rows,emptySet())
        assertTrue(runCatching{NexusCreatorReview.protect(rows,setOf(NexusCorpusProtocol.digest("stone k05")))}.isFailure)
        assertTrue(runCatching{NexusCreatorReview.protect(rows.put(old.put("study",JSONObject())),emptySet())}.isFailure)
        fun refused(entries:List<List<String>>)=assertTrue(runCatching{NexusCreatorReview.prepare(listOf(study)+entries)}.isFailure)
        refused(checks.drop(1))
        refused(checks+listOf(checks.first()))
        for((index,value) in listOf(0 to "other",4 to "wrong.png",5 to "derivative=K01",6 to "height=low")){
            refused(listOf(checks.first().toMutableList().apply{set(index,value)})+checks.drop(1))
        }
    }
    @Test fun onlyTheCompleteSignedInventorySupportsCreatorSuccession(){
        val role=NexusCreatorReview.ROLE
        val domain=checkNotNull(NexusMeasuredProduction.domain("E09"))
        val checks=JSONArray(listOf(domain.check,NexusCreatorReview.STRUCTURE,NexusProductionMatrix.CHECK))
        val scope=JSONObject().put("components",JSONArray().put(role)).put("critical",true).put("requirement","improve")
            .put("metrics",JSONArray().put(domain.metric)).put("conditions",JSONArray(domain.conditions)).put("exactChecks",checks)
        val component=JSONObject().put("independentlyRoutable",false).put("before","a".repeat(64)).put("after","b".repeat(64))
            .put("uses",JSONArray())
        val contract=JSONObject().put("profile","E09").put("activation","whole_revision")
            .put("baseline",component.getString("before")).put("candidate",component.getString("after"))
            .put("capabilities",JSONObject().put(role,scope)).put("components",JSONObject().put(role,component))
        assertFalse(NexusCreatorReview.complete(contract))
        checks.put(NexusCreatorReview.PROPOSALS)
        assertTrue(NexusCreatorReview.complete(contract))
        component.put("independentlyRoutable",true)
        assertFalse(NexusCreatorReview.complete(contract))
        component.put("independentlyRoutable",false)
        contract.put("candidate","c".repeat(64))
        assertFalse(NexusCreatorReview.complete(contract))
        contract.put("candidate",component.getString("after"))
        checks.put(NexusCreatorReview.PROPOSALS)
        assertFalse(NexusCreatorReview.complete(contract))
    }
    @Test fun liveReviewUsesOnlyTheOriginalRequestAndAnExactConfirmation(){
        val pin=NexusPrivateReviewSource.Binding("integrated","a".repeat(64),"a3fea864-b5d0-4fd7-8768-c7bd57c52c53",
            "E09","b".repeat(64),"a".repeat(64),201)
        val interpreter="c".repeat(64)
        fun request(kind:String,text:String,draft:NexusCreatorProposals.Draft?)=
            NexusCreatorProposals.request(pin,interpreter,kind,text,draft)
        val input="Propose a taxonomy for these references"
        val preview=request("K07",input,null)
        assertEquals("nativeMeasuredCreator",preview.getString("method"))
        assertEquals(setOf("method","expected","namespace","producerSha256","resolver","utterance","kind"),
            preview.keys().asSequence().toSet())
        val checked=NexusCreatorProposals.Draft("K07",input,"classify","f".repeat(64))
        val produce=request("K07",input,checked)
        assertEquals(checked.confirmation,produce.remove("confirmation"))
        assertTrue(NexusCorpusProtocol.same(preview,produce))
        assertTrue(runCatching{request("K06",input,checked)}.isFailure)
        assertTrue(runCatching{request("K07",input+" today",checked)}.isFailure)
        assertTrue(runCatching{request("K08",input,null)}.isFailure)
    }
    @Test fun productionStudyRequiresANonOverlappingReferenceAndExplicitConsumer(){
        val row=decode(fields)
        assertEquals("K03",row.getString("target"))
        assertEquals(NexusVisualReview.EMISSION,row.getString("canvasEmission"))
        assertFalse(row.getJSONObject("case").has("canvasEmission"))
        assertFalse(row.getJSONObject("consumer").has("canvasEmission"))
        assertEquals("unfamiliar-composition",row.getString("condition"))
        assertEquals("alcoves",row.getJSONObject("case").getString("brief"))
        assertEquals("atrium",row.getJSONObject("consumer").getString("brief"))
        assertFalse(row.getJSONObject("case").has("consumer"))
        assertTrue(runCatching{decode(fields-"study0")}.isFailure)
        assertTrue(runCatching{decode(fields-"consumerRequest")}.isFailure)
        assertTrue(runCatching{decode(fields+("after" to "east.png"))}.isFailure)
        assertTrue(runCatching{decode(fields+("height" to "128"))}.isFailure)
        assertTrue(runCatching{decode(fields+("consumerBrief" to "@scene"))}.isFailure)
        assertTrue(runCatching{form.encode("Knowledge facts",fields)}.isFailure)
    }
    @Test fun exactDownstreamPinsDoNotReplaceTheEmbeddedCreatorInterpreter(){
        val before=JSONObject().put("E07","creator-interpreter")
        val binding=JSONObject().put("consumer",JSONObject().put("sha256","consumer").put("resolver","consumer-interpreter"))
            .put("competing",JSONObject().put("sha256","fixed-competitor"))
        NexusCreatorReview.pins(before,binding)
        assertEquals("creator-interpreter",before.getString("E07"))
        assertEquals("consumer-interpreter",before.getString("consumer:E07"))
        assertEquals("consumer",before.getString("consumer:E01"))
        assertEquals("fixed-competitor",before.getString("competing:K03"))
        assertTrue(runCatching{NexusCreatorReview.pins(before,binding)}.isFailure)
    }
    @Test fun oneMeasuredIssuedOperationNeverActivatesGenericKnowledge(){
        val details=checkNotNull(NexusMeasuredProduction.domain("E09"))
        val scope=JSONObject().put("conditions",JSONArray(details.conditions)).put("metrics",JSONArray().put(details.metric))
            .put("exactChecks",JSONArray().put(details.check))
        val contract=JSONObject().put("activation","whole_revision").put("profile","E09")
            .put("capabilities",JSONObject().put(NexusCreatorReview.ROLE,scope))
        assertNotEquals(NexusJointActivation.operation("E09"),NexusCreatorReview.ROLE)
        assertTrue(NexusMeasuredProduction.restricted("E09",contract))
        scope.put("exactChecks",JSONArray(listOf(details.check,NexusCreatorReview.STRUCTURE)))
        assertTrue(NexusMeasuredProduction.restricted("E09",contract))
        scope.put("exactChecks",JSONArray(listOf(details.check,NexusVisualReview.CHECK)))
        assertTrue(runCatching{NexusMeasuredProduction.restricted("E09",contract)}.isFailure)
        scope.put("exactChecks",JSONArray().put(details.check))
        scope.getJSONArray("metrics").put("extra")
        scope.getJSONArray("conditions").put("extra")
        scope.getJSONArray("exactChecks").put("extra")
        assertTrue(NexusMeasuredProduction.restricted("E09",contract))
        scope.put("conditions",JSONArray().put(NexusCreatorReview.novel))
        assertTrue(runCatching{NexusMeasuredProduction.restricted("E09",contract)}.isFailure)
    }
}
