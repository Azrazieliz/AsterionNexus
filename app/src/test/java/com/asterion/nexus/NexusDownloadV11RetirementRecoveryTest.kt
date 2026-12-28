package com.asterion.nexus

import com.openlocal.office.core.FgCloudRevision
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11RetirementRecoveryTest {
    private val recovery=NexusDownloadV11RetirementRecovery
    private val old=NexusDownloadV11Contract.Receipt("account","/original.mp4",42L,4096L,"a".repeat(64),"b".repeat(32))
    private fun pin(path:String="/moved/original.mp4",modified:Long=1_800_000_000_000L)=FgCloudRevision.Selection(path,old.remoteId,old.bytes,modified,old.checksum)
    @Test fun crashAfterProviderEffectBeforeAcknowledgmentRecordsOnlyUnavailability(){
        val j=JSONObject().put("state","published");recovery.request(j,old,pin())
        // Provider effect is observed, but acknowledgment was lost.
        val result=recovery.observeAbsence(j,"/moved/original.mp4",100)
        assertEquals(NexusDownloadV11RetirementRecovery.Cause.UNAVAILABLE,result.cause)
        val reopened=JSONObject(j.toString())
        assertEquals(result,recovery.resolution(reopened));assertEquals(NexusDownloadV11RetirementRecovery.Step.LOCAL_ONLY,recovery.step(reopened.getString("state")))
        assertFalse(recovery.mayRetryPresent(reopened,pin()))
        assertEquals("unavailable-unacknowledged",result.cause.terminal)
    }
    @Test fun acknowledgedRequestNeverRetriesEvenIfProviderListingIsStale(){
        val j=JSONObject();recovery.request(j,old,pin());j.put("state","delete-accepted")
        assertFalse(recovery.mayRetryPresent(j,pin()))
        assertEquals(NexusDownloadV11RetirementRecovery.Step.CONFIRM_REQUEST_ABSENCE,recovery.step(j.getString("state")))
        assertEquals(NexusDownloadV11RetirementRecovery.Cause.ACKNOWLEDGED,recovery.observeAbsence(j,pin().path,200).cause)
    }
    @Test fun unknownRequestCanRetryOnlyTheOriginalPositiveExactRevision(){
        val j=JSONObject();recovery.request(j,old,pin())
        assertTrue(recovery.mayRetryPresent(j,pin()));assertFalse(recovery.mayRetryPresent(j,pin(modified=1_800_000_001_000L)))
        assertFalse(recovery.mayRetryPresent(j,pin("/elsewhere/original.mp4")))
        assertEquals(pin().path,recovery.requestPath(j,old,"/later/organization.mp4"))
    }
    @Test fun legacyRequestCannotInventMovedTargetOrRetryWithoutDurableRevision(){
        val j=JSONObject().put("state","delete-requested")
        assertNull(recovery.requestPath(j,old,"/unrelated/moved.mp4"));assertEquals(old.path,recovery.requestPath(j,old,old.path))
        assertFalse(recovery.mayRetryPresent(j,pin(old.path)))
        assertEquals(NexusDownloadV11RetirementRecovery.Cause.UNAVAILABLE,recovery.observeAbsence(j,old.path,300).cause)
    }
    @Test fun committedStoreCanResumeLocalCleanupWithoutCurrentCatalogueOrRemoteProof(){
        val original=JSONObject();recovery.request(original,old,pin());original.put("state","delete-accepted")
        val result=recovery.observeAbsence(original,pin().path,400)
        // Crash after store CAS and before Registry/journal terminal.
        val reopened=JSONObject().put("state","delete-requested")
        assertEquals(result,recovery.recoverCommitted(reopened,old,null,result,500))
        assertEquals(NexusDownloadV11RetirementRecovery.Step.LOCAL_ONLY,recovery.step(reopened.getString("state")))
        assertFalse(recovery.mayRetryPresent(reopened,pin()))
        assertEquals(result,recovery.recoverCommitted(reopened,old,"/moved-again.mp4",result,600))
    }
    @Test fun legacyCommittedOutcomePreservesUnknownTargetAndNeverInventsAck(){
        val j=JSONObject().put("state","delete-requested")
        val result=recovery.recoverCommitted(j,old,"/unrelated/current.mp4",null,700)
        assertEquals(NexusDownloadV11RetirementRecovery.Cause.UNAVAILABLE,result.cause);assertEquals("",result.path)
        assertTrue(j.getBoolean("legacyCommittedRecovered"));assertFalse(recovery.mayRetryPresent(j,pin()))
        val acknowledged=JSONObject().put("state","delete-accepted")
        assertEquals(NexusDownloadV11RetirementRecovery.Cause.ACKNOWLEDGED,recovery.recoverCommitted(acknowledged,old,old.path,null,800).cause)
    }
    @Test fun durableOutcomeCannotBeChangedToAClaimedAcknowledgment(){
        val j=JSONObject();recovery.request(j,old,pin());val result=recovery.observeAbsence(j,pin().path,900)
        try{recovery.record(j,result.copy(cause=NexusDownloadV11RetirementRecovery.Cause.ACKNOWLEDGED));fail("Changed outcome")}
        catch(_:IllegalArgumentException){}
        assertEquals(result,recovery.resolution(j))
    }
}
