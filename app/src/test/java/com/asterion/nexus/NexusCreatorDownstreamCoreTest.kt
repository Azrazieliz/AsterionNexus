package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorDownstreamCoreTest{
    private val p=NexusCorpusProtocol
    private val revision="a".repeat(64);private val sha="b".repeat(64);private val ns="knowledge"
    private val source="雪の行。Use two lines."
    private val span=JSONObject().put("startByte",0).put("endByte",source.toByteArray(Charsets.UTF_8).size)
    private val policy=JSONObject().put("source",source).put("rules",JSONArray().put(JSONObject().put("id","lines")
        .put("kind","constraint").put("span",span)))
    private val literal=p.digest("First.\nSecond.")
    private val context=JSONObject().put("writing",JSONObject().put("mode","open").put("phase","production")
        .put("sectionOrdinal",1).put("sections",1).put("kind","light-novel").put("genres",JSONArray(listOf("Fantasy")))
        .put("genreFlags",JSONObject().put("Fantasy",true)).put("genreCount",1))
    private fun evaluation(status:String)=JSONObject().put("schema","asterion.written-method-evaluation/1").put("trace",JSONArray()
        .put(JSONObject().put("rule","lines").put("kind","constraint").put("span",span).put("status",status)))
    private fun producer(status:String,conditioned:Boolean=true)=JSONObject().put("schema","asterion.writing-methodology-observation/1")
        .put("literalSha256",literal).put("case",context).put("observedFacts",JSONObject().put("lineCount",2))
        .put("policies",JSONArray().put(JSONObject().put("namespace",ns).put("revision",revision).put("sha256",sha)
            .put("writtenSourceSha256",p.digest(source)).put("evaluation",evaluation(status))))
        .put("guidance",JSONArray().put(JSONObject().put("namespace",ns).put("revision",revision).put("sha256",sha).put("rule","lines")
            .put("span",span).put("spanSha256",p.digest(source)).put("sourceSha256",p.digest(source))
            .put("state",if(conditioned)"conditioned-exact-source-span"else "actual-context-capacity-pending")))
    private fun independent(status:String)=JSONObject().put("schema","asterion.retained-written-methodology-use/1")
        .put("namespace",ns).put("revision",revision).put("literalSha256",literal).put("qualityAccepted",false).put("canonicalWrite",false)
        .put("case",context).put("observedFacts",JSONObject().put("lineCount",2)).put("evaluation",evaluation(status))
        .put("mechanism","exact-evaluator").put("contractChunk","c".repeat(64))
    private fun compare(producer:JSONObject,independent:JSONObject)=NexusCreatorDownstreamCore.compare(
        JSONObject().put("literalSha256",literal),producer,independent,policy,ns,revision,sha)
    @Test fun onlyIndependentlyMatchedActualConditionedConstraintsRankPositive(){
        val matched=checkNotNull(compare(producer("satisfied"),independent("satisfied")))
        val summary=NexusCreatorDownstreamCore.summarize(listOf(matched,matched))
        assertEquals(1,summary.getInt("satisfied"));assertTrue(summary.getBoolean("verifiedPositiveUse"))
        assertFalse(summary.getBoolean("causalUtilityEstablished"));assertFalse(summary.getBoolean("productionQualityAccepted"))
        val unused=checkNotNull(compare(producer("satisfied",false),independent("satisfied")))
        assertFalse(NexusCreatorDownstreamCore.summarize(listOf(unused)).getBoolean("verifiedPositiveUse"))
        val forged=producer("satisfied").apply{put("observedFacts",JSONObject().put("lineCount",9))}
        assertNull(compare(forged,independent("satisfied")))
        val altered=independent("satisfied").apply{put("literalSha256","f".repeat(64))}
        assertNull(compare(producer("satisfied"),altered))
    }
    @Test fun failedConstraintOrIndependentEvaluatorDisagreementIsDiagnosticOnly(){
        val failed=checkNotNull(compare(producer("not-satisfied"),independent("not-satisfied")))
        val failure=NexusCreatorDownstreamCore.summarize(listOf(failed))
        assertEquals(1,failure.getInt("failed"));assertTrue(failure.getBoolean("diagnosticFailure"));assertFalse(failure.getBoolean("verifiedPositiveUse"))
        val mismatch=checkNotNull(compare(producer("satisfied"),independent("not-satisfied")))
        val disagree=NexusCreatorDownstreamCore.summarize(listOf(mismatch))
        assertEquals(1,disagree.getInt("evaluatorDisagreements"));assertTrue(disagree.getBoolean("diagnosticFailure"))
        assertFalse(disagree.getBoolean("verifiedPositiveUse"))
    }
    @Test fun sharedAcquiredSemanticReadbackCannotBecomeIndependentPositiveUse(){
        val semantic=JSONObject().put("eventOrder",JSONObject().put("chapter",JSONObject().put("edges",JSONArray())))
        val own=JSONObject(policy.toString())
        own.getJSONArray("rules").getJSONObject(0).put("condition",JSONObject().put("procedure",JSONObject()
            .put("trace",JSONObject().put("from","native").put("path","/writing/semantic/eventOrder/chapter"))
            .put("before","departure").put("after","arrival")))
        val producer=producer("satisfied").put("actualAcquiredSemanticOperands",semantic)
        fun repeat(independent:JSONObject)=NexusCreatorDownstreamCore.compare(JSONObject().put("literalSha256",literal),
            producer,independent,own,ns,revision,sha)
        assertNull(repeat(independent("insufficient-observation")))
        val conditional=independent("satisfied").put("actualAcquiredSemanticOperands",semantic)
            .put("conditionalOnSameAcquiredSemanticReadback",true).put("independentSemanticInterpretationEstablished",false)
        val matched=checkNotNull(repeat(conditional))
        assertEquals(1,matched.getJSONArray("conditionallyRepeatedSemanticConstraints").length())
        assertEquals(0,matched.getJSONArray("verifiedConditionedConstraints").length())
        val summary=NexusCreatorDownstreamCore.summarize(listOf(matched))
        assertFalse(summary.getBoolean("verifiedPositiveUse"))
        assertFalse(summary.getBoolean("diagnosticFailure"))
    }
    @Test fun contextIsBoundToActualRetainedSectionAndCreativePlan(){
        val section=JSONObject().put("literalSha256",literal).put("writtenMethodologyEvidence",producer("satisfied"))
        val native=JSONObject().put("sections",JSONArray().put(section)).put("creative",JSONObject()
            .put("kind","light-novel").put("genres",JSONArray(listOf("Fantasy"))))
        assertEquals("open",checkNotNull(NexusCreatorDownstreamCore.context(native,section,1,1)).first)
        native.getJSONObject("creative").put("genres",JSONArray(listOf("Mystery")))
        assertNull(NexusCreatorDownstreamCore.context(native,section,1,1))
    }
}
