package com.asterion.nexus

import com.asterion.nexus.NexusFirstWriting.Source
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File

/** Only neutral examples and UI handoff invariants. No native learning,
 * original access, signature or issued file is represented here. */
class NexusFirstWritingTest {
    @Test fun rebootDoesNotReserveAnEntireFreshWritingJobForTheExactSignedEnrollment(){
        assertFalse(NexusCreatorTraining.writingNeedsFreshEnrollment(null,true))
        assertFalse(NexusCreatorTraining.writingNeedsFreshEnrollment(0,true))
        assertFalse(NexusCreatorTraining.writingNeedsFreshEnrollment(12,true))
        assertTrue(NexusCreatorTraining.writingNeedsFreshEnrollment(null,false))
        assertThrows(IllegalStateException::class.java){
            NexusCreatorTraining.writingNeedsFreshEnrollment(12,false)
        }
    }

    @Test fun fsyncedWritingFrameUsesRetainedSpansInsteadOfRequestingWorkspaceOrNewCompute(){
        val retained=byteArrayOf(8,12,16)
        val noFreshSpace=NexusCreatorSpans.StorageUnavailable()
        var checked=0
        assertSame(retained,NexusCreatorTraining.storedSlice(retained,
            {checked++},{throw noFreshSpace},{fail("Unexpected new optimizer slice");retained}))
        assertEquals(1,checked)
        val interrupted=java.io.InterruptedIOException("original scope withdrawn")
        assertSame(interrupted,assertThrows(java.io.InterruptedIOException::class.java){
            NexusCreatorTraining.storedSlice(retained,{throw interrupted},
                {fail("Invalid retained result must not fall through to a fresh slice")},{retained})
        })
        assertSame(noFreshSpace,assertThrows(NexusCreatorSpans.StorageUnavailable::class.java){
            NexusCreatorTraining.storedSlice<ByteArray>(null,{fail("No staged file exists")},
                {throw noFreshSpace},{fail("No room for new work");retained})
        })
    }

    @get:Rule val folder = TemporaryFolder()
    private val ui = NexusFirstWriting
    private val p = NexusCorpusProtocol
    private val references = (1..4).map { "local-document-$it" }
    private val texts = listOf("Tell a story.\nA light shone.\n",
        "Nightfall.\nThere is a light.\nThe lantern comes on.\n",
        "There is a lantern.\nA lantern exists.\nentailed\n",
        "One lamp.\nThere was a lamp.\nThe lantern shone.\n").map(p::utf8)
    private val limits = "One scene only."
    private val pin = NexusWritingIntake.inspect(references, texts, limits)
    private val source = Source(pin.job, pin.hashes, pin.records, pin.binding)
    private fun row(step: Int = 4) = JSONObject().put("job", source.job).put("profile", "E07")
        .put("approvalBinding", source.binding).put("step", step).put("steps", 28)
        .put("checkpointSha256", p.digest("checkpoint $step")).put("requestSha256", p.digest("request"))
        .put("complete", step == 28).put("productionSourceBound", step == 28)
        .put("packageCreated", false).put("accepted", false)
    private fun rejects(block: () -> Any?) = assertTrue(runCatching { block() }.isFailure)

    @Test fun orderedRoleSelectionCanReopenOnlyTheSameAssignment() {
        assertEquals(listOf("Language", "Narrative", "Continuity", "Revision"),
            NexusFirstWriting.Role.entries.map { it.title })
        assertEquals(texts.map { p.digest(it.toString(Charsets.UTF_8)) }, source.hashes)
        assertEquals(1, source.records)
        assertEquals(pin, NexusWritingIntake.inspect(references, texts, limits))
        assertNotEquals(pin.job, NexusWritingIntake.inspect(references.reversed(), texts, limits).job)
        assertNotEquals(pin.job, NexusWritingIntake.inspect(references, texts, "New scope").job)
        rejects { source.copy(job = "unbound") }
        rejects { source.copy(records = 0) }
        assertEquals(5,source.copy(records=5).records)
        rejects { ui.read(source.copy(records=5),row(28)) }
        rejects { source.copy(hashes = source.hashes + source.hashes.first()) }
        rejects { source.copy(hashes = List(4) { source.hashes.first() }) }
        rejects { source.copy(binding = "0".repeat(64)) }
    }

    @Test fun theReviewedSelectionReopensAtTheActualFullJournalBoundary() {
        val asset = listOf(File("src/main/assets"), File("app/src/main/assets"))
            .map { File(it, NexusWritingIntake.ASSET) }.first { it.isFile }.readBytes()
        val intake = NexusWritingIntake.request(asset, references, texts, limits, pin)
        val reviewed = p.copy(intake)
        assertEquals(source.job, NexusGenesisWriting.admit(reviewed, false))
        assertEquals(source.binding, NexusGenesisWriting.approval(reviewed))
        val pages = NexusCreatorSpans(folder.newFolder("spans").canonicalFile)
        val retained = pages.stage(reviewed) {}
        val reopened = JSONObject(p.canonical(retained))
        NexusGenesisWriting.same(reopened, intake)
        pages.recheck(reopened)
        assertEquals(source.binding, NexusGenesisWriting.approval(reopened))
        assertEquals(28, NexusGenesisInput.terminal(reopened, source.job, "E07"))
        val otherPin = NexusWritingIntake.inspect(references, texts, "A different scope")
        val other = NexusWritingIntake.request(asset, references, texts, "A different scope", otherPin)
        rejects { NexusGenesisWriting.same(reopened, other) }
    }

    @Test fun useTheSameUtf8BoundaryRulesAsTheComposer() {
        assertTrue(ui.validLimits("  One scenario  "))
        assertTrue(ui.validLimits("é".repeat(1024)))
        for (invalid in listOf(" ", "extra\nline", "X\u200f", "X\uFEFF", "X\uD800", "é".repeat(1025)))
            assertFalse(ui.validLimits(invalid))
    }

    @Test fun creationHandoffRequiresTheExactFullTerminalReceipt() {
        for (step in 4..24 step 4) assertNull(ui.read(source,row(step)).candidate())
        assertNull(ui.read(source,row(28).put("productionSourceBound",false)).candidate())
        val result = checkNotNull(ui.read(source, row(28)).candidate())
        assertEquals(NexusGenesisJobs.Candidate(pin.job, "E07", p.digest("request"), p.digest("checkpoint 28"), 28), result)
        assertEquals(result, NexusFirstGenesis.choices("E07", listOf(result)).single())
        assertEquals(13, NexusFirstGenesis.predecessors("E07").size)
    }

    @Test fun doNotConvertAComponentALabelOrACorruptReceiptIntoAFullRun() {
        for ((key, value) in listOf("job" to "different", "profile" to "E09", "step" to 5,
                "step" to "4", "step" to 4.0, "steps" to 16, "steps" to 32, "approvalBinding" to p.digest("other"),
                "requestSha256" to "unverified", "checkpointSha256" to "0".repeat(64),
                "complete" to true, "accepted" to true, "packageCreated" to true,
                "productionSourceBound" to true, "productionSourceBound" to "false"))
            rejects { ui.read(source, row().put(key, value)) }
        rejects { ui.read(source,row(28).put("complete",false)) }
    }

    @Test fun noSilentReplacementOrRewindDuringAResume() {
        val prior = ui.read(source, row(12))
        val next = ui.read(source, row(20), prior)
        assertEquals(next, ui.read(source, row(20)))
        rejects { ui.read(source, row(8), prior) }
        rejects { ui.read(source, row(12), prior) }
        rejects { ui.read(source, row(16).put("requestSha256",p.digest("new")), prior) }
        rejects { ui.read(source, row(16).put("checkpointSha256",prior.checkpoint), prior) }
        rejects { ui.read(source, row(28), ui.read(source, row(28))) }
    }
}
