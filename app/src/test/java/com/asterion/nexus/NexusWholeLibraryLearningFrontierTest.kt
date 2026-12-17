package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusWholeLibraryLearningFrontierTest {
    private val none = "0".repeat(64)
    private fun digest(i: Long) = i.toString(16).padStart(64,'0')
    private fun scope(count: Long) = NexusWholeLibraryLearningFrontier.Scope(
        digest(1),digest(2),"E01",digest(3),count,64L shl 20,
        NexusWholeLibraryLearningFrontier.jobForApproval(digest(1)),digest(4),digest(5))
    private fun observations(first: Long,last: Long) = (first..last).map { ordinal ->
        NexusWholeLibraryLearningFrontier.Observation(ordinal,ordinal,digest(ordinal+10),digest(ordinal+100),4096)
    }
    private fun checkpoint(page: NexusWholeLibraryLearningFrontier.Page) = JSONObject()
        .put("step",page.last).put("libraryEvidenceScope",page.scope.digest).put("sourceRevision",page.scope.digest)
        .put("cursors",JSONObject().put("stage-0",page.last))
        .put("parameters",JSONObject().put("parameter/fixture",digest(page.last+7)))
    private fun receipt(page: NexusWholeLibraryLearningFrontier.Page): JSONObject = JSONObject()
        .put("schema",NexusWholeLibraryLearningFrontier.ABI).put("scopeSha256",page.scope.digest)
        .put("approvalSha256",page.scope.approvalSha256).put("manifestSha256",page.scope.manifestSha256)
         .put("profile",page.scope.profile).put("recipeSha256",page.scope.recipeSha256)
        .put("ownerSha256",page.scope.ownerSha256).put("job",page.scope.job)
        .put("hostSignerSha256",page.scope.hostSignerSha256)
        .put("eligibleCount",page.scope.eligibleCount).put("maximumStorageBytes",page.scope.maximumStorageBytes)
        .put("firstOrdinal",page.first).put("lastOrdinal",page.last)
        .put("priorReceiptSha256",page.previous?.receiptSha256 ?: none)
        .put("pageSha256",page.digest).put("lineageSha256",page.lineage)
        .put("optimizerStep",page.last).put("checkpoint",checkpoint(page))
        .put("optimizerSha256",NexusWholeLibraryLearningFrontier.digest(checkpoint(page)))
        .put("finiteOptimizerMovement",true).put("acquisitionPerformed",true)
        .put("qualified",false).put("activated",false)

    @Test fun privateWireDoesNotEscapeSerdeLiteralSlashes() {
        val raw = NexusWholeLibraryLearningFrontier.bytes(JSONObject()
            .put("schema","asterion.library-component-acquisition/1").put("parameter/codec","\n"))
        assertEquals("{\"parameter/codec\":\"\\n\",\"schema\":\"asterion.library-component-acquisition/1\"}",
            raw.toString(Charsets.UTF_8))
    }

    @Test fun wholeScopeHasNoSixteenOriginalCeilingAndFinishesOnlyAtItsHorizon() {
        val scope = scope(33)
        var current: NexusWholeLibraryLearningFrontier.Checkpoint? = null
        for ((first,last) in listOf(1L to 16L,17L to 32L,33L to 33L)) {
            val page = NexusWholeLibraryLearningFrontier.Page(scope,current,observations(first,last))
            current = NexusWholeLibraryLearningFrontier.transition(page,receipt(page))
            assertEquals(last,current.optimizerStep)
            assertEquals(last == 33L,current.complete)
        }
        assertTrue(checkNotNull(current).complete)
        assertThrows(IllegalArgumentException::class.java) {
            NexusWholeLibraryLearningFrontier.Page(scope,current,observations(34,34))
        }
    }

    @Test fun theExistingVisualProposalCanBeSealedToTheFullSchedule() {
        val scope = scope(120_000L)
        val proposal = NexusCreatorCurriculum(scope.job,scope.profile,scope.approvalSha256,1)
            .wholeLibraryVisualPlan(scope.eligibleCount,NexusWholeLibraryLearningFrontier.MAX_PAGE)
        assertEquals(120_000L,proposal.getJSONObject("acquisition").getLong("steps"))
        assertEquals(16,proposal.getJSONObject("acquisition").getInt("checkpoint_every"))
        assertEquals("E01",proposal.getJSONObject("architecture").getString("profile"))
    }

    @Test fun theFilesJobIsStableCanonicalV4AndBoundToTheSpecificApproval() {
        val scope = scope(33)
        val native = java.util.UUID.fromString(scope.job)
        assertEquals(4,native.version())
        assertEquals(2,native.variant())
        assertEquals(scope.job,NexusWholeLibraryLearningFrontier.jobForApproval(scope.approvalSha256))
        assertEquals("2ed41355-3f8e-43d9-9fcd-9bf30e1015d5",
            NexusWholeLibraryLearningFrontier.jobForApproval("0123456789abcdef".repeat(4)))
        assertFalse(scope.job == NexusWholeLibraryLearningFrontier.jobForApproval(digest(2)))
        assertThrows(IllegalArgumentException::class.java) {
            scope.copy(job = NexusWholeLibraryLearningFrontier.jobForApproval(digest(2)))
        }
    }

    @Test fun signedPendingShapeRejoinsOnlyItsExactCurrentAndPreparedPage() {
        val scope = scope(33)
        val first = NexusWholeLibraryLearningFrontier.Page(scope,null,observations(1,16))
        val current = NexusWholeLibraryLearningFrontier.transition(first,receipt(first))
        val second = NexusWholeLibraryLearningFrontier.Page(scope,current,observations(17,32))
        val native = receipt(second)
        val encoded = NexusWholeLibraryLearningFrontier.Pending.prepare(second,native).wire()
        val reopened = NexusWholeLibraryLearningFrontier.Pending.open(scope,encoded)
        assertEquals(NexusWholeLibraryLearningFrontier.Pending.Match.NEXT,reopened.match(current))
        assertEquals(reopened.candidate.receiptSha256,reopened.requireSamePage(second).receiptSha256)
        assertEquals(NexusWholeLibraryLearningFrontier.Pending.Match.ALREADY_COMMITTED,
            reopened.match(reopened.candidate))
        assertThrows(IllegalArgumentException::class.java) { reopened.match(null) }
        val switched = observations(17,32).mapIndexed { i,row ->
            if (i == 0) row.copy(sampleSha256 = digest(90)) else row
        }
        assertThrows(IllegalArgumentException::class.java) {
            reopened.requireSamePage(NexusWholeLibraryLearningFrontier.Page(scope,current,switched))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NexusWholeLibraryLearningFrontier.Pending.open(scope.copy(hostSignerSha256=digest(99)),encoded)
        }
    }

    @Test fun journalCannotAcceptScopeSubstitutionOrResetAfterProcessRestart() {
        val scope = scope(100_000)
        val first = NexusWholeLibraryLearningFrontier.Page(scope,null,observations(1,16))
        val current = NexusWholeLibraryLearningFrontier.transition(first,receipt(first))
        val next = NexusWholeLibraryLearningFrontier.Page(scope,current,observations(17,21))
        assertFalse(current.complete)
        for (tampered in listOf(receipt(next).put("priorReceiptSha256",none),
            receipt(next).put("optimizerStep",5), receipt(next).put("optimizerSha256",current.optimizerSha256),
            receipt(next).put("pageSha256",first.digest), receipt(next).put("acquisitionPerformed",false),
            receipt(next).put("qualified",true))) {
            assertThrows(IllegalArgumentException::class.java) {
                NexusWholeLibraryLearningFrontier.transition(next,tampered)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            NexusWholeLibraryLearningFrontier.Page(scope.copy(manifestSha256=digest(99)),current,observations(17,21))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NexusWholeLibraryLearningFrontier.Page(scope,current,observations(18,21))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NexusWholeLibraryLearningFrontier.Page(scope,current,observations(17,33))
        }
    }
}
