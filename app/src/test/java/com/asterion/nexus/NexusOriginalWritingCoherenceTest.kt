package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusOriginalWritingCoherenceTest {
    private val h="a".repeat(64)
    private val other="b".repeat(64)
    private fun claim(from:String,to:String,predicate:String="before",scope:String="harbour",commitment:String="asserted",negative:Boolean=false)=
        JSONObject().put("atom",JSONObject().put("predicate",predicate).put("scope",scope).put("negative",negative)
            .put("arguments",JSONArray(listOf(JSONObject().put("type","event").put("entity",from),JSONObject().put("type","event").put("entity",to)))))
            .put("commitment",commitment).put("speaker",if(commitment=="quoted")"Mira"else JSONObject.NULL)
            .put("span",JSONArray(listOf(0,1))).put("spanSha256",h)
    private fun observed(n:Int,vararg claims:JSONObject,manuscript:String=h,parser:String=h,literal:String=other)=
        NexusOriginalWritingCoherence.section(manuscript,n,JSONObject().put("schema","asterion.writing-narrative-observation/1")
            .put("literalSha256",literal).put("parserProgramDigest",parser).put("independentAcceptance",false).put("canonicalWrite",false)
            .put("claims",JSONArray(claims.toList())))
    @Test fun wholeWorkingLineageFindsOpposingOrderBeyondImmediatePredecessor(){
        val ledger=NexusOriginalWritingCoherence.Ledger()
        ledger.prior(observed(2,claim("storm","departure"),manuscript=other))
        ledger.current(observed(1,claim("departure","landfall")))
        ledger.current(observed(2,claim("festival","night")))
        ledger.current(observed(3,claim("landfall","storm")))
        val found=ledger.finish()
        assertEquals(1,found.conflicts.size)
        val conflict=found.conflicts.single()
        assertEquals(3,conflict.current.source.section)
        assertEquals(listOf("storm","departure"),conflict.earlier.map{it.edge.from})
        assertEquals(other,conflict.earlier.first().source.manuscript)
        assertFalse(found.wire().getBoolean("canonicalWrite"))
    }
    @Test fun noInventionFromAttributionCausationOrDifferentStoryScope(){
        val ledger=NexusOriginalWritingCoherence.Ledger()
        ledger.prior(observed(1,claim("storm","departure"),claim("a","b"),claim("b","a")))
        ledger.current(observed(1,claim("departure","storm",commitment="quoted"),claim("departure","storm",predicate="causes"),
            claim("departure","storm",scope="dream"),claim("departure","storm",negative=true),claim("a","b")))
        ledger.current(observed(2,claim("departure","storm"),parser=other))
        assertTrue(ledger.finish().conflicts.isEmpty())
    }
    @Test fun retakeMustExplicitlyRepairAndPreserveUnrelatedAssertions(){
        fun assess(vararg rows:JSONObject):NexusOriginalWritingCoherence.Assessment{
            val ledger=NexusOriginalWritingCoherence.Ledger()
            ledger.current(observed(1,claim("storm","departure")))
            ledger.current(observed(2,*rows))
            return ledger.finish()
        }
        val unrelated=claim("sunset","night")
        val original=assess(claim("departure","storm"),unrelated)
        val removed=assess(unrelated)
        val repaired=assess(claim("departure","storm",predicate="after"),unrelated)
        val loss=assess(claim("storm","departure"))
        val regression=assess(claim("storm","departure"),unrelated,claim("a","b"))
        assertFalse(NexusOriginalWritingCoherence.explicitRepair(original,removed,2))
        assertFalse(NexusOriginalWritingCoherence.explicitRepair(original,loss,2))
        assertTrue(NexusOriginalWritingCoherence.explicitRepair(original,repaired,2))
        // New compatible details do not erase the existing exact propositions.
        assertTrue(NexusOriginalWritingCoherence.explicitRepair(original,regression,2))
    }
    @Test fun disappearingNativeObservationAndNewOpposingEdgeCannotPass(){
        val before=NexusOriginalWritingCoherence.Ledger().apply{
            current(observed(1,claim("storm","departure")))
            current(observed(2,claim("festival","night")))
        }.finish()
        val noReadback=NexusOriginalWritingCoherence.Ledger().apply{current(observed(1,claim("storm","departure")))}.finish()
        val more=NexusOriginalWritingCoherence.Ledger().apply{
            current(observed(1,claim("storm","departure")))
            current(observed(2,claim("festival","night"),claim("departure","storm")))
        }.finish()
        assertFalse(NexusOriginalWritingCoherence.noNewIssues(before,noReadback))
        assertFalse(NexusOriginalWritingCoherence.noNewIssues(before,more))
    }
    private fun access(predicate:String="knows",negative:Boolean=false,actor:String="Mira",matter:String="sealed map",
                       scope:String="harbour",commitment:String="asserted")=
        JSONObject().put("atom",JSONObject().put("predicate",predicate).put("scope",scope).put("negative",negative)
            .put("arguments",JSONArray(listOf(JSONObject().put("type","character").put("entity",actor),
                JSONObject().put("type","object").put("entity",matter)))))
            .put("commitment",commitment).put("speaker",if(commitment=="quoted")"Tovan"else JSONObject.NULL)
            .put("span",JSONArray(listOf(0,1))).put("spanSha256",h)
    @Test fun wholeLineageDetectsUnexplainedKnowledgeChangeButNotInterveningLearning(){
        fun assess(vararg middle:JSONObject):NexusOriginalWritingCoherence.Assessment{
            val l=NexusOriginalWritingCoherence.Ledger()
            l.prior(observed(4,access(negative=true),manuscript=other))
            l.current(observed(1,claim("storm","departure"),*middle))
            l.current(observed(2,claim("dawn","noon")))
            l.current(observed(3,access()))
            return l.finish()
        }
        val problem=assess()
        val conflict=problem.accessConflicts.single()
        assertEquals(other,conflict.earlier.source.manuscript)
        assertEquals(3,conflict.current.source.section)
        assertEquals(1,problem.accessWire().getInt("unexplainedTransitionCount"))
        assertTrue(assess(access("learns")).accessConflicts.isEmpty())
        assertTrue(assess(access("discovers")).accessConflicts.isEmpty())
        assertEquals(1,assess(access("learns",actor="Rho"),access("learns",scope="dream"),access("learns",commitment="quoted"),access("learns",negative=true)).accessConflicts.size)
    }
    @Test fun gapParserScopeAndAmbiguousKnowledgeAreNotInventedContinuity(){
        val l=NexusOriginalWritingCoherence.Ledger()
        l.current(observed(1,access(negative=true)));l.gap();l.current(observed(3,access()))
        l.current(observed(4,access(negative=true),access()));l.current(observed(5,access()))
        l.current(observed(6,access(negative=true),parser=other))
        l.current(observed(7,access(scope="dream"),parser=other))
        assertTrue(l.finish().accessConflicts.isEmpty())
        val partial=JSONObject().put("schema","asterion.writing-narrative-observation/1")
            .put("literalSha256",h).put("parserProgramDigest",h).put("canonicalWrite",false).put("independentAcceptance",false)
            .put("claims",JSONArray(listOf(access(negative=true)))).put("crossWindowSemanticContinuityUnverified",true)
        val unknown=NexusOriginalWritingCoherence.section(h,1,partial)
        assertNull(unknown.access)
        val windows=NexusOriginalWritingCoherence.Ledger()
        windows.current(unknown);windows.current(observed(2,access()))
        assertTrue(windows.finish().accessConflicts.isEmpty())
    }
    @Test fun accessRepairExplainsCorrectActorScopeAndStateWithoutLosingOtherClaims(){
        fun assess(vararg rows:JSONObject):NexusOriginalWritingCoherence.Assessment{
            val l=NexusOriginalWritingCoherence.Ledger()
            l.current(observed(1,access(negative=true)))
            l.current(observed(2,*rows))
            return l.finish()
        }
        val unrelated=claim("storm","departure")
        val before=assess(access(),unrelated)
        assertEquals(1,before.accessConflicts.size)
        assertTrue(NexusOriginalWritingCoherence.explicitAccessRepair(before,assess(access(),access("learns"),unrelated),2))
        assertFalse(NexusOriginalWritingCoherence.explicitAccessRepair(before,assess(access(),access("learns",actor="Tovan"),unrelated),2))
        assertFalse(NexusOriginalWritingCoherence.explicitAccessRepair(before,assess(access("learns"),unrelated),2))
        assertFalse(NexusOriginalWritingCoherence.explicitAccessRepair(before,assess(access(negative=true),unrelated),2))
        assertFalse(NexusOriginalWritingCoherence.explicitAccessRepair(before,assess(access(),access("learns")),2))
        assertFalse(NexusOriginalWritingCoherence.explicitAccessRepair(before,assess(access(),access(negative=true),access("learns"),unrelated),2))
        val other=access(actor="Rho")
        val different=assess(access(),other,unrelated)
        assertFalse(NexusOriginalWritingCoherence.explicitAccessRepair(different,
            assess(access(),access("learns"),other,access(actor="Rho",negative=true),unrelated),2))
    }
    @Test fun forgettingRequiresAffirmativeSameTypedMatterTransition(){
        fun assess(vararg middle:JSONObject):NexusOriginalWritingCoherence.Assessment{
            val l=NexusOriginalWritingCoherence.Ledger()
            l.current(observed(1,access()))
            l.current(observed(2,access(negative=true),*middle));return l.finish()
        }
        assertTrue(assess(access("forgets")).accessConflicts.isEmpty())
        assertEquals(1,assess(access("forgets",negative=true),access("forgets",matter="other map")).accessConflicts.size)
    }
    @Test fun verifiedNativeClaimNeedsWholeExactUtf8LiteralAndScalarOffsets(){
        val file=java.io.File.createTempFile("native-manuscript", ".txt")
        try{
            val text="é🌒 alpha";val bytes=text.toByteArray(Charsets.UTF_8);file.writeBytes(byteArrayOf(1,2)+bytes+byteArrayOf(9))
            val row=claim("storm","departure").put("span",JSONArray(listOf(1,2))).put("spanSha256",NexusCorpusProtocol.digest("🌒"))
            val digest=NexusCorpusProtocol.digest(text)
            assertEquals(listOf(row),NexusOriginalLiteralWitness.verified(file,2,bytes.size.toLong(),digest,listOf(row)){})
            assertTrue(runCatching{NexusOriginalLiteralWitness.verified(file,2,bytes.size.toLong(),other,listOf(row)){}}.isFailure)
            val falseSpan=JSONObject(row.toString()).put("span",JSONArray(listOf(2,3)))
            assertTrue(runCatching{NexusOriginalLiteralWitness.verified(file,2,bytes.size.toLong(),digest,listOf(falseSpan)){}}.isFailure)
        }finally{file.delete()}
    }
    @Test fun methodRetakeCannotLoseAnActuallyObservedRule(){
        fun section(status:String):JSONObject{
            val rule=JSONObject().put("rule","one").put("kind","constraint").put("span",JSONObject().put("start",0)).put("status",status)
            val policy=JSONObject().put("namespace","method").put("revision",h).put("sha256",other).put("policyDigest",h)
                .put("evaluation",JSONObject().put("trace",JSONArray(listOf(rule))))
            val evidence=JSONObject().put("literalSha256",h).put("policies",JSONArray(listOf(policy)))
            return JSONObject().put("literalSha256",h).put("writtenMethodologyEvidence",evidence)
        }
        assertTrue(NexusOriginalWritingCoherence.methodologyNoRegression(section("satisfied"),section("satisfied")))
        assertFalse(NexusOriginalWritingCoherence.methodologyNoRegression(section("satisfied"),section("insufficient-observation")))
        assertFalse(NexusOriginalWritingCoherence.methodologyNoRegression(section("not-satisfied"),section("exempt")))
        assertFalse(NexusOriginalWritingCoherence.methodologyNoRegression(section("satisfied"),JSONObject()))
    }
}
