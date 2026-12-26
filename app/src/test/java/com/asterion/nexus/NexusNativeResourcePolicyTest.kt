package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeResourcePolicyTest {
    private val mib=1024L*1024
    private fun grant(storage:Long=32*mib,writes:Long=64*mib)=NexusNativeTaskOptions.Admission(
        JSONObject(),NexusNativeTaskOptions.defaultResources(),128*mib,storage,writes)

    @Test fun diskHeadroomAndOwnerLimitsAreIndependent(){
        val admitted=NexusNativeTaskOptions.scratchGrant(grant(),128*mib)!!
        assertEquals(16*mib,admitted.storageBytes)
        assertEquals(64*mib,admitted.writeBytes)
        assertEquals(32*mib,NexusNativeTaskOptions.scratchGrant(grant(),256*mib)!!.storageBytes)
        assertNull(NexusNativeTaskOptions.scratchGrant(grant(),7*mib))
        assertNull(NexusNativeTaskOptions.scratchGrant(grant(writes=mib-1),256*mib))
    }

    @Test fun sessionBudgetUsesActualOpeningFields(){
        val policy=NexusNativeTaskOptions.sessionBudget(grant())
        assertEquals(setOf("work","read_bytes","output_bytes","memory_bytes","depth","branches"),
            policy.keys().asSequence().toSet())
        assertEquals(256*mib,policy.getLong("memory_bytes"))
        assertEquals(128,policy.getInt("depth"))
    }

    @Test fun fullAcquisitionUsesTheApprovedWorkForAllVisitedBranches(){
        val admission=grant()
        val inspection=NexusNativeTaskOptions.sessionBudget(admission)
        val acquisition=NexusNativeTaskOptions.acquisitionBudget(admission)
        assertEquals(100_000L,inspection.getLong("branches"))
        assertEquals(acquisition.getLong("work"),acquisition.getLong("branches"))
        for(field in listOf("work","read_bytes","output_bytes","memory_bytes","depth"))
            assertEquals(inspection.getLong(field),acquisition.getLong(field))
        assertEquals(acquisition.getLong("branches"),
            NexusNativeTaskOptions.checkedSessionBudget(acquisition,admission).getLong("branches"))
        assertTrue(runCatching{NexusNativeTaskOptions.checkedSessionBudget(
            acquisition.put("work",acquisition.getLong("work")+1),admission)}.isFailure)
    }

    @Test fun resourceGrantRejectsCoercedOrRoundedIntegers(){
        val trust=JSONObject().put("trustedKeys",JSONObject().put("test",
            org.json.JSONArray().put("a".repeat(64))))
        for(raw in listOf("1.5","1e30","9223372036854775808","\"1048576\"")){
            val json=trust.toString().dropLast(1)+",\"maximumStoreBytes\":"+raw+"}"
            assertTrue(raw,runCatching{NexusNativeTaskOptions.parse(json)}.isFailure)
        }
    }

    @Test fun openingCannotExceedOwnerCeilings(){
        val options=JSONObject().put("budget",NexusNativeTaskOptions.sessionBudget(grant()).put("memory_bytes",257*mib))
        assertTrue(runCatching{NexusNativeTaskOptions.applyOpeningGrant(options,grant())}.isFailure)
        val injected=JSONObject().put("accelerationQualifications",JSONObject())
        assertTrue(runCatching{NexusNativeTaskOptions.applyOpeningGrant(injected,grant())}.isFailure)
    }

    @Test fun independentlyIssuedEnvelopeMustComeFromSelectedTrust(){
        // Structural host fixture only, not a valid signature or hardware qualification.
        val key="a".repeat(64)
        val trust=JSONObject().put("trustedKeys",JSONObject().put("evaluator",org.json.JSONArray().put(key)))
        val body=JSONObject().put("issuer","evaluator").put("schema","asterion.accelerator-qualification/1")
            .put("subject",JSONObject().put("namespace","receiver"))
        val proof=JSONObject().put("publicKey",key).put("signature","b".repeat(128))
        val row=JSONObject().put("body",body).put("proof",proof)
        val evidence=JSONObject().put("authorities",org.json.JSONArray().put("evaluator"))
            .put("receipts",org.json.JSONArray().put(row))
        val raw=trust.put("accelerationQualifications",evidence)
        val selected=NexusNativeTaskOptions.parse(raw.toString())
        val options=JSONObject()
        NexusNativeTaskOptions.applyOpeningGrant(options,selected)
        assertEquals(evidence.toString(),options.getJSONObject("accelerationQualifications").toString())
        body.getJSONObject("subject").put("namespace","evaluator")
        assertTrue(runCatching{NexusNativeTaskOptions.parse(raw.toString())}.isFailure)
        body.getJSONObject("subject").put("namespace","receiver")
        raw.put("revokedKeys",org.json.JSONArray().put(key))
        assertTrue(runCatching{NexusNativeTaskOptions.parse(raw.toString())}.isFailure)
    }

    @Test fun selectedGrantCannotInjectScratchPath(){
        val trust=JSONObject().put("trustedKeys",JSONObject().put("test",
            org.json.JSONArray().put("a".repeat(64))))
        val raw=JSONObject(trust.toString()).put("maximumScratchStorageBytes",16*mib)
            .put("maximumScratchWriteBytes",64*mib)
        val parsed=NexusNativeTaskOptions.parse(raw.toString())
        assertEquals(16*mib,parsed.maximumScratchStorageBytes)
        assertEquals(64*mib,parsed.maximumScratchWriteBytes)
        assertTrue(runCatching{NexusNativeTaskOptions.parse(raw.put("inferenceScratch",
            JSONObject().put("directory","/untrusted")).toString())}.isFailure)
    }

    @Test fun nativeJournalChargesOnlyGrowthAboveThePhoneReserve(){
        assertEquals(24*mib,NexusNativeTaskOptions.journalCapacity(64*mib,8*mib,96*mib))
        assertEquals(8*mib,NexusNativeTaskOptions.journalCapacity(64*mib,8*mib,64*mib))
        org.junit.Assert.assertTrue(runCatching{NexusNativeTaskOptions.journalCapacity(64*mib,0,64*mib)}.isFailure)
        org.junit.Assert.assertTrue(runCatching{NexusNativeTaskOptions.journalCapacity(64*mib,65*mib,Long.MAX_VALUE)}.isFailure)
    }

    @Test fun candidatePreparationUsesCurrentHeadroomWithoutChangingTheEditionGrant(){
        val owner=NexusPhoneBudget.Edition(128*mib,256*mib)
        val approved=NexusNativeTaskOptions.Admission(JSONObject(),owner.resources(),owner.candidate)
        val live=NexusResidentBudget.preparationWindow(owner.memory,128*mib)
        assertEquals(112*mib,live)
        assertEquals(live,owner.stagingBudget(approved,live).getLong("memory_bytes"))
        assertEquals(256*mib,approved.resources.getLong("memory_bytes"))
        assertTrue(runCatching{owner.stagingBudget(approved,owner.memory+1)}.isFailure)
        assertTrue(runCatching{NexusResidentBudget.preparationWindow(owner.memory,2*mib)}.exceptionOrNull()
            is NexusResidentBudget.MemoryPressure)
    }

    @Test fun audioPeakCountsOneWavOnlyOnTheVerifiedPrivateVolume(){
        assertEquals(520*mib,NexusPhoneBudget.privateAudioPeak(512*mib,8*mib,true))
        assertEquals(1032*mib,NexusPhoneBudget.privateAudioPeak(512*mib,8*mib,false))
    }

    @Test fun inspectionShrinksOnlyTheObservedMemoryAndKeepsTheSignedPolicyIntact(){
        val original=NexusNativeTaskOptions.sessionBudget(grant())
        val options=JSONObject().put("compute",false).put("edit",false).put("trustedKeys",JSONObject())
            .put("revision","a".repeat(64)).put("preservedBaselineSha256","b".repeat(64))
            .put("budget",original)
        NexusResidentBudget.inspectionWindow(options,128*mib)
        val reduced=options.getJSONObject("budget")
        assertEquals(112*mib,reduced.getLong("memory_bytes"))
        assertEquals(256*mib,original.getLong("memory_bytes"))
        for(key in listOf("work","read_bytes","output_bytes","depth","branches"))
            assertEquals(original.getLong(key),reduced.getLong(key))
        assertEquals("a".repeat(64),options.getString("revision"))
        assertEquals("b".repeat(64),options.getString("preservedBaselineSha256"))
        NexusResidentBudget.inspectionWindow(options,1024*mib)
        assertSame(reduced,options.getJSONObject("budget"))
        assertTrue(runCatching{NexusResidentBudget.inspectionWindow(options,1*mib)}.exceptionOrNull()
            is NexusResidentBudget.MemoryPressure)
    }

    @Test fun onlySealedReadOnlyRevisionInspectionCanUseTheAdaptiveWindow(){
        val options=JSONObject().put("compute",false).put("edit",false).put("trustedKeys",JSONObject())
            .put("budget",NexusNativeTaskOptions.sessionBudget(grant()))
        for(key in listOf("developmentAudio","artistOriginals","learning","revision","compute","edit")){
            val request=JSONObject(options.toString()).put(key,true)
            assertTrue(key,runCatching{NexusResidentBudget.inspectionWindow(request,32*mib)}.isFailure)
            assertEquals(256*mib,request.getJSONObject("budget").getLong("memory_bytes"))
        }
    }

    @Test fun wrappedRefusalCannotResetOptimizerHistoryOrOverwriteQualifiedRoutes(){
        for(code in listOf("E_RESOURCE_EXHAUSTED","E_LIMIT","E_BUDGET","E_THERMAL","E_CANCELLED","E_UNAVAILABLE")){
            val failure=java.lang.reflect.InvocationTargetException(RuntimeException(java.io.IOException("$code: opening")))
            assertSame(code,failure,runCatching{NexusResidentBudget.preserveJournal(failure)}.exceptionOrNull())
        }
        for(damage in listOf("E_INTEGRITY: E_RESOURCE_EXHAUSTED","E_AUTHORITY: expired",
            "E_LIMITED_SECRET: not a resource code","E_EVIDENCE: comparison digest mismatch"))
            assertNull(NexusResidentBudget.journalRefusal(java.io.IOException(damage)))
    }
}
