package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorAdvanceTest {
    private val advance=NexusCreatorAdvance
    private val policy=NexusCreatorSuccession
    private val p=NexusCorpusProtocol
    private fun h(label:String)=p.digest(label)
    private fun campaign()=JSONObject().put("profile","E09").put("follow",true).put("maximumTrials",3)
        .put("round",1).put("id","campaign").put(policy.FIELD,policy.POLICY)
        .put("phase","review").put("background",true).put("continueRetained",true)
        .put("trial",h("candidate")).put("comparison",h("comparison"))

    @Test fun noChargePermissionNoPendingTrialOrNoRemainingRoundMeansNoOffer(){
        val offer=checkNotNull(advance.offer(campaign()))
        assertEquals(2,offer.round)
        assertEquals(h("candidate"),offer.candidate)
        for(state in listOf(campaign().put("background",false),campaign().put("continueRetained",false),
            campaign().put("phase","learning"),campaign().put("round",3),campaign().put("comparison",""),
            campaign().apply{remove(policy.FIELD)},campaign().put(advance.PENDING,JSONObject()),
            campaign().put(advance.START,JSONObject())))assertNull(advance.offer(state))
    }

    @Test fun reviewPurposeCannotBeReinterpretedAfterClosingOrReplacingACampaign(){
        val selected=advance.purpose(campaign(),h("comparison"))
        assertTrue(selected is NexusCreatorAdvance.Offer)
        val idle=advance.purpose(null,"")
        val closed=advance.purpose(campaign().put("phase","closed"),"")
        assertTrue(idle is NexusCreatorAdvance.Private && closed is NexusCreatorAdvance.Private)
        assertTrue(runCatching{advance.confirm(idle,closed)}.isFailure)
        for(next in listOf(idle,closed,advance.purpose(campaign().put("id","another"),h("comparison")),
            advance.purpose(campaign().put("settings",JSONObject().put("changed",true)),h("comparison")))){
            assertTrue(runCatching{advance.confirm(selected,next)}.isFailure)
        }
        for(row in listOf(campaign().put("background",false),campaign().put("phase","monitoring"),
            campaign().put(advance.PENDING,JSONObject()),campaign().put("phase","ready").put(advance.START,JSONObject()))){
            assertTrue(runCatching{advance.purpose(row,h("comparison"))}.isFailure)
        }
        assertTrue(runCatching{advance.purpose(campaign(),h("stale"))}.isFailure)
    }

    @Test fun ordinaryTrialNeedsTheExactFrozenSuiteAndResumeBinding(){
        val ready=campaign().put("phase","ready")
        val first=advance.purpose(ready,h("initial"))
        assertTrue(first is NexusCreatorAdvance.Trial)
        assertTrue(runCatching{advance.confirm(first,advance.purpose(ready,h("other")))}.isFailure)
        val resumed=advance.purpose(campaign().put("phase","claimed").put("job","one").put("approval",h("source")),h("comparison"))
        val pin=NexusCreatorIntake.Pin("one",h("source"),"K06")
        advance.confirm(resumed,resumed,pin)
        assertTrue(runCatching{advance.confirm(resumed,resumed,pin.copy(job="two"))}.isFailure)
        assertTrue(runCatching{advance.confirm(resumed,resumed,pin.copy(binding=h("other")))}.isFailure)
        assertTrue(runCatching{advance.confirm(first,resumed)}.isFailure)
    }

    private fun row(name:String,purpose:String)=NexusCreatorAdvance.Case(purpose,"K06",name,
        "clock/ticks=24\nclock/end=@different clock/start").row()
    private fun retained()=JSONObject().put("baseline",h("old")).put("automatic",true).put("activate",true)
        .put(NexusCreatorReview.FIELD,JSONObject().put("consumer",h("illustration")))
        .put("cases",JSONArray().put(row("kept","novel")).put(row("retained","difficult")))
    private fun incoming()=JSONArray().put(row("first","novel")).put(row("second","novel"))
        .put(row("third","difficult")).put(row("fourth","difficult"))

    private fun succession(names:List<String>,suite:JSONObject=retained(),
                           sources:Set<String> = setOf(h("lesson"))):JSONArray {
        val controls=JSONObject().put("consumerEvidence",JSONArray().put(h("consumer")))
            .put("competingEvidence",JSONArray().put(h("rival")))
        return advance.successorCases(setOf(h("historical work")),controls,suite,
            sources,setOf(h("held work")),listOf("Observed lesson"),names.mapIndexed { i,name ->
                NexusCreatorAdvance.Case(if(i<2)"novel" else "difficult","K06",name,"clock/ticks=24")
            }) {}
    }

    @Test fun noCaseCanRepeatAnEarlierSlotOrNewSiblingAcrossUnicodeSpellings(){
        val name="Café turn"
        val alias="  CAFE\u0301\u00a0\u2002TURN "
        val original=retained()
        original.getJSONArray("cases").getJSONObject(0).put("brief",name)
        val frozen=advance.projected(original,h("new"))
        assertEquals(2,succession(listOf("Sun","Moon"),frozen).length())
        assertTrue(runCatching{succession(listOf(alias),frozen)}.isFailure)
        assertTrue(runCatching{succession(listOf(name,alias))}.isFailure)
        original.getJSONArray("cases").getJSONObject(1).put("brief",alias)
        assertTrue(runCatching{succession(listOf("Sun"),original)}.isFailure)
    }

    @Test fun sourceParentsAndProtectedIdentitiesAreExclusionsNotLearningGrants(){
        val frozen=retained().put("used",JSONArray().put(h("earlier work")))
        frozen.getJSONArray("cases").getJSONObject(1).put("source",h("archived source"))
            .put("lineage",JSONArray().put(h("archived parent")))
        for(pin in listOf("earlier work","historical work","consumer","rival","held work","archived source",
            "archived parent","kept")){
            assertTrue(runCatching{succession(listOf(pin.uppercase()),frozen)}.isFailure)
            assertTrue(runCatching{succession(listOf("Fresh"),frozen,setOf(h("fresh lesson"),h(pin)))}.isFailure)
        }
        assertTrue(runCatching{succession(listOf("observed \t Lesson"))}.isFailure)
        assertTrue(runCatching{succession(listOf("lesson"))}.isFailure)
    }

    @Test fun prospectiveWorkloadIsDeterministicProtectsAllOldCasesAndNeverAppendsTwice(){
        val old=retained()
        val signature=p.digest(old)
        val next=advance.projected(old,h("new"))
        val afterCrash=advance.projected(old,h("new"))
        val additional=incoming()
        NexusProductionComparison.creatorWorkload(next,additional)
        NexusProductionComparison.creatorWorkload(afterCrash,additional)
        assertTrue(p.same(afterCrash,next))
        assertEquals(signature,p.digest(old))
        assertEquals(2,next.getInt("protectedCases"))
        assertEquals(6,next.getJSONArray("cases").length())
        assertTrue(next.getBoolean("automatic")&&next.getBoolean("activate"))
        for(i in 0..1)assertEquals("preserve",next.getJSONArray("cases").getJSONObject(i).getString("purpose"))
        assertTrue(runCatching { NexusProductionComparison.creatorWorkload(next,additional) }.isFailure)
        assertTrue(runCatching { advance.projected(old,h("old")) }.isFailure)
        assertTrue(runCatching { advance.projected(old.put("activate",false),h("new")) }.isFailure)
    }

    @Test fun omittedFamiliesAndRepeatedInstructionsCannotStartAutomaticLearning(){
        for(input in listOf(incoming().apply{remove(0)},incoming().put(row("  KEPT  ","novel")),
            incoming().put(row("First","difficult")),incoming().put(row("more","preserve")))){
            assertTrue(runCatching {
                NexusProductionComparison.creatorWorkload(advance.projected(retained(),h("new")),input)
            }.isFailure)
        }
    }

    @Test fun replayReconstructsTheSameProtectedPrefixBeforeAndAfterEnrollment(){
        val prior=retained().put("policy",NexusPairedDecision.policy)
        val base=advance.projected(prior,h("new"))
        val enrolled=p.copy(base)
        val additions=incoming()
        NexusProductionComparison.creatorWorkload(enrolled,additions)
        val receipt=JSONObject().put("protected",p.digest(base)).put("comparison",p.digest(enrolled))
        for(state in listOf(base,enrolled)){
            val before=p.digest(state)
            assertTrue(p.same(base,advance.replayBase(state,receipt,additions)))
            assertEquals(before,p.digest(state))
            val changed=incoming()
            changed.getJSONObject(0).put("brief","Replacement")
            assertTrue(runCatching{advance.replayBase(state,receipt,changed)}.isFailure)
        }
        val controls=JSONObject().put("consumerEvidence",JSONArray().put(h("consumer")))
            .put("competingEvidence",JSONArray().put(h("rival")))
        val oldInput=incoming()
        oldInput.getJSONObject(0).put("brief","café")
        oldInput.getJSONObject(1).put("brief","cafe\u0301")
        assertTrue(runCatching{advance.verifyRows(emptySet(),controls,base,setOf(h("lesson")),
            emptySet(),listOf("new lesson"),oldInput){}}.exceptionOrNull() is NexusCreatorAdvance.CaseConflict)
    }

    @Test fun signedClaimPrefixExcludesEarlierReceiptsButNotTheInterruptedJobItself(){
        val journal=JSONObject().put("complete",true).put("lineageComplete",true)
            .put("acquiredRoots",JSONArray().put(h("learned")))
        val prior=campaign().put("phase","ready").put("used",JSONArray().put(h("intervention")))
            .put("creatorExclusions",JSONArray().put(h("prior work")))
        val expected=setOf(h("learned"),h("intervention"),h("prior work"))
        assertEquals(expected,advance.replayHistory(prior,journal))
        val claimed=p.copy(prior).put("phase","claimed").put("creatorExclusionsBeforeClaim",1)
        claimed.getJSONArray("creatorExclusions").put(h("new lesson"))
        assertEquals(expected,advance.replayHistory(claimed,journal))
        assertEquals(expected,advance.replayHistory(claimed.put("phase","learning"),journal))
        assertTrue(runCatching{advance.replayHistory(claimed.put("creatorExclusionsBeforeClaim",3),journal)}.isFailure)
        assertTrue(runCatching{advance.replayHistory(prior,journal.put("lineageComplete",false))}.isFailure)
    }

    @Test fun expiredUnclaimedReservationNeverTransfersOrConsumesTheLearnedParent(){
        val origin=JSONObject().put("baseline",h("candidate")).put("parent",h("checkpoint")).put("request",h("request"))
        val next=campaign().apply{remove("trial");remove("comparison")}
            .put("phase","ready").put("round",2).put("settings",JSONObject()).put("origin",origin)
            .put("monitoredParent",JSONObject().put("trial",h("candidate")).put("comparison",h("comparison")))
        val voucher=JSONObject().put("schema","nexus.next-creator-acquisition/1").put("campaign","campaign")
            .put("round",2).put("parent",h("candidate")).put("earlier",h("comparison"))
            .put("parentCheckpoint",h("checkpoint")).put("parentRequest",h("request")).put("expires",100L)
        next.put(advance.START,voucher)
        assertNull(advance.expiredUnclaimed(next,99))
        assertEquals(voucher,advance.expiredUnclaimed(next,100))
        assertEquals(voucher,advance.expiredUnclaimed(next.put("background",false),101))
        assertTrue(p.same(origin,next.getJSONObject("origin")))
        for(field in listOf("job","request","approval","comparison","storage","visualLocator","advancedBy","lastSlice"))
            assertNull(advance.expiredUnclaimed(p.copy(next).put(field,"already reserved"),101))
        for(phase in listOf("claimed","learning","review"))
            assertNull(advance.expiredUnclaimed(p.copy(next).put("phase",phase),101))
        val wrong=p.copy(next)
        wrong.getJSONObject(advance.START).put("parentRequest",h("other"))
        assertTrue(runCatching{advance.expiredUnclaimed(wrong,101)}.isFailure)
    }

    @Test fun onlyExactExpiredPreclaimProjectionAndMarkerAreRemoved(){
        val parent=h("candidate")
        val prefix=JSONObject().put("baseline",parent).put("automatic",false).put("protectedCases",1)
            .put("cases",JSONArray().put(JSONObject().put("purpose","preserve")))
        val reserved=p.copy(prefix).put("automatic",true).apply{
            getJSONArray("cases").put(JSONObject().put("purpose","novel"))
        }
        val voucher=JSONObject().put("parent",parent).put("parentCheckpoint",h("checkpoint"))
            .put("parentRequest",h("request")).put("comparison",p.digest(reserved))
            .put("protected",p.digest(prefix)).put("job","expired")
        val acquired=JSONObject().put("checkpointSha256",h("checkpoint")).put("requestSha256",h("request"))
        val activation=JSONObject().put("candidate",parent).put("competenceProfile",h("certificate"))
        fun state()=JSONObject().put("acquisition",p.copy(acquired)).put("activation",p.copy(activation))
            .put("revisions",JSONArray().put(parent)).put("probeReview",p.copy(reserved))
            .put("learning",JSONObject().put("job","expired").put("state","running"))
        val exact=state()
        assertTrue(advance.releaseExpiredState(exact,voucher))
        assertTrue(p.same(prefix,exact.getJSONObject("probeReview")))
        assertTrue(p.same(acquired,exact.getJSONObject("acquisition")))
        assertTrue(p.same(activation,exact.getJSONObject("activation")))
        assertTrue(exact.isNull("learning"))
        assertFalse(advance.releaseExpiredState(exact,voucher)) // restart after identity-only commit
        val changed=state()
        changed.getJSONObject("probeReview").put("ownerEdit",true)
        val edited=p.copy(changed.getJSONObject("probeReview"))
        assertTrue(advance.releaseExpiredState(changed,voucher))
        assertTrue(p.same(edited,changed.getJSONObject("probeReview")))
        for(blocked in listOf(
            state().put("learning",JSONObject().put("job","other").put("state","running")),
            state().put("learning",JSONObject().put("job","expired").put("state","running").put("checkpoint",JSONObject())),
            state().put("candidates",JSONArray().put(h("another"))),
            state().put("activation",JSONObject().put("candidate",h("other")))
        )){
            val before=p.digest(blocked)
            assertTrue(runCatching{advance.releaseExpiredState(blocked,voucher)}.isFailure)
            assertEquals(before,p.digest(blocked))
        }
    }

    @Test fun enrollmentRequiresSameMonitoredParentComparisonAndFreshPermit(){
        val next=campaign().put("phase","ready").put("round",2).put("settings",JSONObject())
            .put("origin",JSONObject().put("baseline",h("candidate")).put("parent",h("checkpoint")).put("request",h("request")))
            .put("monitoredParent",JSONObject().put("trial",h("candidate")).put("comparison",h("comparison")))
        val voucher=JSONObject().put("schema","nexus.next-creator-acquisition/1").put("campaign","campaign")
            .put("round",2).put("parent",h("candidate")).put("earlier",h("comparison"))
            .put("parentCheckpoint",h("checkpoint")).put("parentRequest",h("request")).put("expires",Long.MAX_VALUE)
        advance.requireSuccessor(next,voucher)
        for(field in listOf("campaign","parent","earlier","parentCheckpoint","parentRequest"))
            assertTrue(runCatching { advance.requireSuccessor(next,p.copy(voucher).put(field,h("wrong"))) }.isFailure)
        for(state in listOf(p.copy(next).put("round",3),p.copy(next).put("continueRetained",false),
            p.copy(next).put("phase","review"),p.copy(next).put("settings",JSONObject().put("extra",true))))
            assertTrue(runCatching { advance.requireSuccessor(state,voucher) }.isFailure)
        assertTrue(runCatching { advance.requireSuccessor(next,voucher.put("expires",1L)) }.isFailure)
    }
}
