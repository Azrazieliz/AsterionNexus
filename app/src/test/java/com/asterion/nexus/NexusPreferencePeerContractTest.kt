package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusPreferencePeerContractTest{
    private val p=NexusPreferencePeerContract
    private fun statement()=JSONObject().put("schema",p.SCHEMA).put("domain","literary").put("eventId","123e4567-e89b-12d3-a456-426614174000")
        .put("ownerConfirmed",true).put("facet",JSONObject().put("role","work").put("key","pacing").put("value","measured"))
        .put("score",0).put("ratingScale",com.ailm.android.runtime.PersonalRating.SCHEMA).put("observedAt",200L).put("expectedRevision",7L)
    @Test fun zeroAndScopedCorrectionRemainExact(){
        val row=statement().put("context",JSONObject().put("project","current novel"))
        val parsed=p.statement(p.parse(row.toString()),300L)
        assertEquals(0,parsed.score);assertEquals(7L,parsed.expected);assertEquals("current novel",parsed.scope.context["project"])
        assertEquals(-100,p.statement(JSONObject(row.toString()).put("score",-100),300L).score)
    }
    @Test fun rejectsUnknownAndUnauthenticatedMutationFields(){
        for(row in listOf(statement().put("score",JSONObject.NULL),statement().put("ownerConfirmed",false),statement().put("score","0"),statement().put("rawChat","private"),statement().put("expectedRevision",1.1),
            statement().apply{remove("ratingScale")},statement().put("ratingScale","legacy-unsigned"),statement().put("score",-101)))
            assertTrue(runCatching{p.statement(row,300L)}.isFailure)
    }
    @Test fun noUnscopedDumpOrArbitraryAction(){
        assertTrue(runCatching{p.read(JSONObject().put("schema",p.SCHEMA))}.isFailure)
        assertTrue(runCatching{p.read(JSONObject().put("schema",p.SCHEMA).put("domain","music").put("limit",1000))}.isFailure)
        assertTrue(runCatching{p.read(JSONObject().put("schema",p.SCHEMA).put("domain","music").put("path","/private"))}.isFailure)
    }
    @Test fun exactEvidenceIsStillScopedAndUnambiguous(){
        val row=JSONObject().put("schema",p.SCHEMA).put("domain","literary").put("evidenceIds",org.json.JSONArray(listOf("observation-1","observation-2")))
        assertEquals(listOf("observation-1","observation-2"),p.evidence(row).ids)
        assertTrue(runCatching{p.evidence(row.put("offset",1))}.isFailure)
        row.remove("offset")
        assertTrue(runCatching{p.evidence(row.put("evidenceIds",org.json.JSONArray(listOf("duplicate","duplicate"))))}.isFailure)
    }
    @Test fun comparisonIsActualScopedOrdinalChoiceNotARating(){
        val row=JSONObject().put("schema",p.SCHEMA).put("domain","literary").put("eventId","123e4567-e89b-12d3-a456-426614174000")
            .put("ownerConfirmed",true).put("preferredEventId","source-A").put("otherEventId","source-B")
            .put("observedAt",200L).put("expectedRevision",7L)
        assertEquals("source-A",p.comparison(row,300L).preferred)
        assertTrue(p.comparison(JSONObject(row.toString()).put("equal",true),300L).equal)
        assertTrue(runCatching{p.comparison(JSONObject(row.toString()).put("equal","true"),300L)}.isFailure)
        assertTrue(runCatching{p.comparison(row.put("score",100),300L)}.isFailure)
        row.remove("score");assertTrue(runCatching{p.comparison(row.put("otherEventId","source-A"),300L)}.isFailure)
    }
    @Test fun exactWorkComparisonAcceptsUnratedPairButNotAutomaticOrNumericLabels(){
        val authority="123e4567-e89b-12d3-a456-426614174000"
        val row=JSONObject().put("schema",p.SCHEMA).put("domain","Books").put("eventId",authority)
            .put("ownerConfirmed",true).put("judgement","personal-appreciation").put("preferredSha256","a".repeat(64))
            .put("otherSha256","b".repeat(64)).put("observedAt",200L).put("expectedRevision",7L).put("expectedAuthority",authority)
        val result=p.workComparison(row,300L);assertEquals("a".repeat(64),result.preferredSha);assertEquals(authority,result.expectedAuthority)
        assertTrue(p.workComparison(JSONObject(row.toString()).put("equal",true),300L).equal)
        assertTrue(runCatching{p.workComparison(JSONObject(row.toString()).put("equal",1),300L)}.isFailure)
        val invalid=listOf(JSONObject(row.toString()).put("score",100),JSONObject(row.toString()).put("ownerConfirmed",false),
            JSONObject(row.toString()).put("judgement","technical-suitability"),JSONObject(row.toString()).put("otherSha256","a".repeat(64)),
            JSONObject(row.toString()).apply{remove("expectedAuthority")},JSONObject(row.toString()).put("preferredSha256","/private"))
        for(bad in invalid)assertTrue(runCatching{p.workComparison(bad,300L)}.isFailure)
    }
    @Test fun exactWorkFeatureFeedbackSeparatesZeroUnknownAndTechnicalAssessment(){
        val authority="123e4567-e89b-12d3-a456-426614174000"
        val row=statement().put("domain","Audio").put("judgement","personal-appreciation").put("sha256","b".repeat(64))
            .put("facet",JSONObject().put("role","acoustic").put("key","dynamics").put("value","quiet"))
            .put("featureSource","owner-described").put("expectedAuthority",authority).put("context",JSONObject().put("situation","evening"))
        val zero=p.workFeatureRating(row,300L)
        assertEquals(0,zero.score);assertEquals("evening",zero.scope.context["situation"]);assertEquals("b".repeat(64),zero.sha)
        assertNull(p.workFeatureRating(JSONObject(row.toString()).put("score",JSONObject.NULL),300L).score)
        assertEquals(-90,p.workFeatureRating(JSONObject(row.toString()).put("score",-90),300L).score)
        for(bad in listOf(JSONObject(row.toString()).apply{remove("score")},JSONObject(row.toString()).apply{remove("ratingScale")},
            JSONObject(row.toString()).put("ratingScale","legacy-unsigned"),JSONObject(row.toString()).put("score",-101),JSONObject(row.toString()).put("score","0"),
            JSONObject(row.toString()).put("ownerConfirmed",false),JSONObject(row.toString()).put("judgement","technical-quality"),
            JSONObject(row.toString()).put("featureSource","automatic"),JSONObject(row.toString()).put("sha256","/private"),
            JSONObject(row.toString()).apply{remove("expectedAuthority")},
            JSONObject(row.toString()).put("facet",JSONObject().put("role","owner-quality-dimension").put("key","fidelity").put("value","quality"))))
            assertTrue(runCatching{p.workFeatureRating(bad,300L)}.isFailure)
    }
    @Test fun onlyActualExplicitVoluntaryRequestReopensCalibration(){
        val row=JSONObject().put("schema",p.SCHEMA).put("domain","artistic")
        assertFalse(p.calibration(row).voluntary)
        row.put("voluntary",true)
        assertTrue(runCatching{p.calibration(row)}.isFailure)
        row.put("ownerConfirmed",true)
        assertTrue(runCatching{p.calibration(row)}.isFailure)
        row.put("expectedAuthority","123e4567-e89b-12d3-a456-426614174000")
        assertTrue(p.calibration(row).voluntary)
        assertTrue(runCatching{p.read(row)}.isFailure)
        assertTrue(runCatching{p.calibration(row.put("ownerConfirmed",false))}.isFailure)
    }
    @Test fun unresolvedSubjectConsultationIsBoundedAndReadOnly(){
        val row=JSONObject().put("schema",p.SCHEMA)
        assertEquals(10,p.unknownSubjectLimit(row));assertEquals(50,p.unknownSubjectLimit(row.put("limit",50)))
        assertTrue(runCatching{p.unknownSubjectLimit(row.put("limit",51))}.isFailure)
        assertTrue(runCatching{p.unknownSubjectLimit(row.put("limit",1).put("identityAccepted",true))}.isFailure)
    }
    @Test fun unresolvedSubjectContinuationIsBoundedByExistingConsultation(){
        val row=JSONObject().put("schema",p.SCHEMA).put("limit",5)
        val cursor=NexusPreferencePeerContract.UnknownSubjectContinuation("a".repeat(64),1L,4,false,
            NexusUnknownSubjectPagination.GroupKey(7,"b".repeat(64)),null,listOf("c".repeat(64)))
        assertEquals(cursor,p.unknownSubjects(row.put("continuation",cursor.wire())).continuation)
        assertTrue(runCatching{p.unknownSubjects(row.put("limit",4))}.isFailure)
        row.put("limit",5)
        assertTrue(runCatching{p.unknownSubjects(row.put("continuation",cursor.wire().put("beforePair",15L)))}.isFailure)
        val pairs=cursor.copy(groupsComplete=true,afterGroup=null,beforePair=null)
        assertEquals(pairs,p.unknownSubjects(row.put("continuation",pairs.wire())).continuation)
        assertTrue(runCatching{p.unknownSubjects(row.put("continuation",pairs.wire().put("acceptedGroups",org.json.JSONArray(listOf("a".repeat(64),"b".repeat(64))))))}.isFailure)
    }
    @Test fun skippedCalibrationHasNoJudgement(){
        val row=JSONObject().put("schema",p.SCHEMA).put("domain","artistic").put("candidateId","test").put("disposition","skipped").put("revision",4L)
        assertEquals("skipped",p.receipt(row).disposition)
        assertTrue(runCatching{p.receipt(row.put("score",100))}.isFailure)
    }
    @Test fun consultationRejectsStaleRevisionAndForeignKnowledgeAuthority(){
        val id="123e4567-e89b-12d3-a456-426614174000"
        val request=JSONObject().put("schema",p.SCHEMA).put("domain","literary").put("expectedAuthority",id).put("expectedRevision",7L)
        val scope=p.read(request)
        val result=JSONObject().put("knowledgeAuthority",id).put("knowledgeSchema","asterion.owner-knowledge/1").put("revision",7L)
        assertSame(result,p.validateCurrent(scope,result,7L,id))
        assertTrue(runCatching{p.validateCurrent(scope,result,8L,id)}.isFailure)
        assertTrue(runCatching{p.validateCurrent(scope,result.put("revision",8L),8L,id)}.isFailure)
        result.put("revision",7L).put("knowledgeAuthority","1a2e4567-e89b-12d3-a456-426614174000")
        assertTrue(runCatching{p.validateCurrent(scope,result,7L,id)}.isFailure)
        assertEquals(7L,p.evidence(request.put("evidenceIds",org.json.JSONArray(listOf("exact-source")))).scope.expectedRevision)
        assertEquals(id,p.statement(statement().put("expectedAuthority",id),300L).expectedAuthority)
    }
    @Test fun qualitativeOwnerContextCannotActAsTasteRatingOrAgentDirective(){
        val authority="123e4567-e89b-12d3-a456-426614174000"
        val row=statement().put("domain","working-habits").put("context",JSONObject().put("recipient","interim assistant").put("project","current project"))
            .put("affirmed",false).put("expectedAuthority",authority)
        row.remove("score");row.remove("ratingScale")
        val p0=p.proposition(row,300L)
        assertFalse(p0.affirmed);assertEquals("interim assistant",p0.scope.context["recipient"]);assertEquals(authority,p0.expectedAuthority)
        assertTrue(runCatching{p.proposition(JSONObject(row.toString()).put("score",0),300L)}.isFailure)
        assertTrue(runCatching{p.proposition(JSONObject(row.toString()).put("affirmed","false"),300L)}.isFailure)
        assertTrue(runCatching{p.proposition(JSONObject(row.toString()).put("ownerConfirmed",false),300L)}.isFailure)
        assertTrue(runCatching{p.proposition(JSONObject(row.toString()).apply{remove("expectedAuthority")},300L)}.isFailure)
        assertTrue(runCatching{p.proposition(JSONObject(row.toString()).put("execute",true),300L)}.isFailure)
    }
    @Test fun improvementCommunicationDoesNotAuthorizeChanges(){
        val receipt=JSONObject().put("schema",p.SCHEMA).put("profile","E07").put("reportId","a".repeat(64)).put("disposition","presented")
        assertEquals("presented",p.improvementReceipt(receipt).disposition)
        assertTrue(runCatching{p.improvementReceipt(JSONObject(receipt.toString()).put("disposition","approved"))}.isFailure)
        assertTrue(runCatching{p.improvementReceipt(JSONObject(receipt.toString()).put("ownerConfirmed",true))}.isFailure)
    }
    @Test fun independentlyPreparedAgendaIsBoundedAndFenced(){
        val authority="123e4567-e89b-12d3-a456-426614174000"
        val initial=JSONObject().put("schema",p.SCHEMA)
        assertNull(p.agenda(initial).after)
        val next=JSONObject(initial.toString()).put("after",JSONObject().put("domain","literary").put("term","[\"treatment\",\"pace\",\"quiet\"]"))
        assertTrue(runCatching{p.agenda(next)}.isFailure)
        next.put("expectedAuthority",authority).put("expectedRevision",7L).put("limit",3)
        assertEquals("literary",p.agenda(next).after?.domain)
        assertEquals(7L,p.agenda(next).revision)
        assertTrue(runCatching{p.agenda(JSONObject(next.toString()).put("ownerConfirmed",true))}.isFailure)
        assertTrue(runCatching{p.agenda(JSONObject(next.toString()).put("limit",51))}.isFailure)
        assertTrue(p.CALIBRATION_AGENDA in p.operations)
    }
    @Test fun usagePurposeProposalReceiptsCannotSupplyOwnerJudgment(){
        val authority="123e4567-e89b-12d3-a456-426614174000"
        val query=JSONObject().put("schema",p.SCHEMA).put("expectedAuthority",authority).put("expectedRevision",7L)
        assertEquals(authority,p.usageQuery(query).authority)
        val receipt=JSONObject().put("schema",p.SCHEMA).put("expectedAuthority",authority)
            .put("sha256","a".repeat(64)).put("revision",7L).put("observedAt",100L).put("disposition","presented")
        assertEquals("presented",p.usageReceipt(receipt).disposition)
        assertTrue(runCatching{p.usageReceipt(JSONObject(receipt.toString()).put("score",80))}.isFailure)
        assertTrue(runCatching{p.usageReceipt(JSONObject(receipt.toString()).put("purpose","appreciation"))}.isFailure)
        assertTrue(runCatching{p.usageReceipt(JSONObject(receipt.toString()).apply{remove("expectedAuthority")})}.isFailure)
        assertTrue(p.USAGE_AGENDA in p.operations&&p.USAGE_RECEIPT in p.operations)
    }
    @Test fun genuineLiteralScopeIsNotTruncatedToDemonstrationSize(){
        val text="Original concluding text in any language. ".repeat(40)+"\nSecond exact line."
        val context=JSONObject()
        repeat(24){context.put("context-$it","value-$it")}
        val row=statement().put("context",context)
        row.getJSONObject("facet").put("value",text)
        val result=p.statement(p.parse(row.toString()),300L)
        assertEquals(text,result.value)
        assertEquals(24,result.scope.context.size)
        context.put("CONTEXT-0","conflicting")
        assertTrue(runCatching{p.statement(row,300L)}.isFailure)
    }
    @Test fun preparedScopeContinuationPreservesExactContext(){
        val authority="123e4567-e89b-12d3-a456-426614174000"
        val after=JSONObject().put("domain","literary").put("term","scope-term")
            .put("context",JSONObject().put("purpose","reading").put("situation","evening"))
        val row=JSONObject().put("schema",p.SCHEMA).put("expectedAuthority",authority).put("expectedRevision",8L).put("after",after)
        val actual=JSONObject(requireNotNull(p.agenda(row).after).scope)
        assertEquals("reading",actual.getString("purpose"));assertEquals("evening",actual.getString("situation"))
    }
    @Test fun delegatedInvestigationReceiptRequiresExactReviewedSourceAndActualResult(){
        val report="a".repeat(64)
        val result=JSONObject().put("schema","asterion.control.nexus-improvement-result/1")
            .put("profile","E03").put("reportId",report).put("project","fixture-project").put("repositoryId","fixture-repository").put("repositoryRevision","fixture-revision")
            .put("sourceSnapshotDigest","b".repeat(64)).put("indexTaskId","index-1").put("authorizationId","123e4567-e89b-12d3-a456-426614174000")
            .put("jobId","job-1").put("resultDigest","c".repeat(64)).put("resultState","isolated-source-candidate")
            .put("outcome","isolated-candidate-verified").put("candidateDigest","d".repeat(64)).put("ownerConfirmed",true)
            .put("sourceModified",false).put("publicationAuthorized",false).put("behaviorQualified",false)
        fun wire(body:JSONObject)=JSONObject().put("schema",p.SCHEMA).put("profile","E03").put("reportId",report)
            .put("disposition","investigation-result").put("result",body).put("receiptSha256",NexusCorpusProtocol.digest(body))
        assertEquals(result.getString("resultDigest"),p.improvementReceipt(wire(result)).result!!.getString("resultDigest"))
        assertTrue(runCatching{p.improvementReceipt(wire(result).put("receiptSha256","0".repeat(64)))}.isFailure)
        for(bad in listOf(JSONObject(result.toString()).put("ownerConfirmed",false),JSONObject(result.toString()).put("behaviorQualified",true),
            JSONObject(result.toString()).put("publicationAuthorized",true),JSONObject(result.toString()).put("reportId","e".repeat(64)),
            JSONObject(result.toString()).apply{remove("candidateDigest")},JSONObject(result.toString()).apply{remove("resultDigest")},
            JSONObject(result.toString()).put("outcome","queued")))assertTrue(runCatching{p.improvementReceipt(wire(bad))}.isFailure)
        val unresolved=JSONObject(result.toString()).put("outcome","investigation-unresolved").apply{remove("candidateDigest")}
        assertEquals("investigation-unresolved",p.improvementReceipt(wire(unresolved)).result!!.getString("outcome"))
        assertNull(p.improvementReceipt(JSONObject().put("schema",p.SCHEMA).put("profile","E03").put("reportId",report).put("disposition","presented")).result)
    }

    @Test fun usageContinuationRequiresExactAuthorityAndIndexPosition(){
        val authority="123e4567-e89b-12d3-a456-426614174000"
        val after=NexusPreferencePeerContract.UsagePosition(987L,"b".repeat(64))
        val query=JSONObject().put("schema",p.SCHEMA).put("after",after.wire()).put("limit",4)
        assertTrue(runCatching{p.usageQuery(query)}.isFailure)
        query.put("expectedAuthority",authority).put("expectedRevision",11L)
        assertEquals(after,p.usageQuery(query).after)
        assertTrue(runCatching{p.usageQuery(JSONObject(query.toString()).put("after",after.wire().put("last",0L)))}.isFailure)
        assertTrue(runCatching{p.usageQuery(JSONObject(query.toString()).put("after",after.wire().put("sha256","not-sha")))}.isFailure)
    }
    @Test fun reviewedHostProgressRequiresExactIndependentBehaviorAndLocalActivation(){
        val report="a".repeat(64);val base="1".repeat(40);val originalTree="2".repeat(40);val next="3".repeat(40);val tree="4".repeat(40)
        val result=JSONObject().put("schema","asterion.control.nexus-improvement-result/2")
            .put("profile","E08").put("reportId",report).put("project","fixture-project").put("repositoryId","fixture-repository").put("repositoryRevision",base)
            .put("sourceSnapshotDigest","b".repeat(64)).put("indexTaskId","index-1").put("authorizationId","123e4567-e89b-12d3-a456-426614174000")
            .put("jobId","job-1").put("resultDigest","c".repeat(64)).put("resultState","isolated-source-candidate")
            .put("outcome","reviewed-source-activated").put("candidateDigest","d".repeat(64)).put("ownerConfirmed",true)
            .put("sourceModified",true).put("publicationAuthorized",false).put("behaviorQualified",true)
        fun test(t:String,code:Int,id:Char)=JSONObject().put("tree",t).put("exitCode",code).put("testReceipt",id.toString().repeat(64))
            .put("runner","isolated_container").put("witness","actual reviewed test")
        val host=JSONObject().put("schema","asterion.control.nexus-repair-observation/1")
        for(key in listOf("profile","reportId","authorizationId","jobId","resultDigest","candidateDigest","sourceSnapshotDigest","repositoryId"))host.put(key,result.get(key))
        host.put("phase","activated").put("sequence",2).put("approvalDigest","e".repeat(64)).put("packageDigest","f".repeat(64))
            .put("baselineCommit",base).put("candidateCommit",next).put("candidateTree",tree).put("branch","refs/heads/reviewed/nexus")
            .put("targetBaseline",test(originalTree,1,'5')).put("regressionBaseline",test(originalTree,0,'6'))
            .put("targetCandidate",test(tree,0,'7')).put("regressionCandidate",test(tree,0,'8'))
            .put("sourceModified",true).put("behaviorQualified",true).put("publicationAuthorized",false).put("installed",false)
        fun wire(value:JSONObject,observation:JSONObject):JSONObject{
            val raw=observation.toString()
            val body=JSONObject(value.toString()).put("hostObservationJson",raw).put("qualificationReceiptDigest",NexusCorpusProtocol.digest(raw))
            return JSONObject().put("schema",p.SCHEMA).put("profile","E08").put("reportId",report)
                .put("disposition","investigation-result").put("result",body).put("receiptSha256",NexusCorpusProtocol.digest(body))
        }
        assertEquals("reviewed-source-activated",p.improvementReceipt(wire(result,host)).result!!.getString("outcome"))
        val rollback=JSONObject(host.toString()).put("phase","rolled-back").put("sequence",3).put("sourceModified",false)
        assertEquals("reviewed-source-rolled-back",p.improvementReceipt(wire(JSONObject(result.toString()).put("outcome","reviewed-source-rolled-back").put("sourceModified",false),rollback)).result!!.getString("outcome"))
        val failed=JSONObject(host.toString()).apply{
            for(key in listOf("candidateCommit","candidateTree","targetBaseline","regressionBaseline","targetCandidate","regressionCandidate"))remove(key)
        }.put("schema","asterion.control.nexus-repair-failure/1").put("phase","qualification-failed").put("sequence",1)
            .put("sourceModified",false).put("behaviorQualified",false).put("failedStage","targetCandidate")
            .put("failedTest",test(tree,1,'7').put("expectedExitCode",0).put("witnessObserved",false))
        val failedResult=JSONObject(result.toString()).put("outcome","independent-qualification-failed").put("sourceModified",false).put("behaviorQualified",false)
        assertFalse(p.improvementReceipt(wire(failedResult,failed)).result!!.getBoolean("behaviorQualified"))
        assertTrue(runCatching{p.improvementReceipt(wire(failedResult,JSONObject(failed.toString()).put("failedTest",test(tree,0,'7').put("expectedExitCode",0).put("witnessObserved",true))))}.isFailure)
        for(bad in listOf(JSONObject(host.toString()).put("installed",true),JSONObject(host.toString()).put("candidateDigest","9".repeat(64)),
            JSONObject(host.toString()).put("targetBaseline",test(originalTree,0,'5')),JSONObject(host.toString()).put("targetCandidate",test(originalTree,0,'7')),
            JSONObject(host.toString()).put("regressionCandidate",test(tree,1,'8')),JSONObject(host.toString()).put("sequence",1)))
            assertTrue(runCatching{p.improvementReceipt(wire(result,bad))}.isFailure)
    }

}
