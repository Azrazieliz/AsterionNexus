package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/** Neutral text authored for this test. No production authorization or
 * application identity is produced by building the draft sample pages. */
class NexusWritingIntakeTest {
    @get:Rule val folder = TemporaryFolder()
    private val intake = NexusWritingIntake
    private val refs = listOf("local/language", "local/narrative", "local/continuity", "local/revision")
    private val limits = "Engineering-only draft, not an accepted edition."
    private val text = listOf("Décris la pluie.\r\nDes nuages arrivent.\r\n",
        "Quiet lake.\nClouds.\nClouds and rain.",
        "The sky is grey.\nThe sky is blue.\ncontradicted",
        "its cloudy.\nIt's cloudy.\nThe rain is coming.")
    private val raw = text.map { it.toByteArray() }
    private val pin = intake.inspect(refs, raw, limits)
    private fun asset() = listOf(File("src/main/assets"), File("app/src/main/assets"))
        .map { File(it, intake.ASSET) }.first { it.isFile }.readBytes()
    private fun request() = intake.request(asset(), refs, raw, limits, pin)

    @Test fun oneRunOptionsAreBoundToThisExactJobAndCannotOverrideAnotherGrant() {
        val owner = NexusLearningExperiment.WritingChoice(pin.job, pin.binding, pin.maximumStorageBytes)
        val selected = owner.copy(units = 17_000_000_000L, matrix = NexusMatrixDeviceCheck.GPU,
            optimizer = NexusLearningExperiment.MODE)
        val receipt = request()
        val unchanged = NexusLearningExperiment.settings("E07")
        NexusLearningExperiment.bind(receipt, null, writing = selected)
        val auth = receipt.getJSONObject("authority")
        assertEquals(17_000_000_000L, auth.getLong("maximumSliceWork"))
        assertEquals(NexusMatrixDeviceCheck.GPU, NexusMatrixDeviceCheck.mode(auth))
        assertEquals(NexusLearningExperiment.MODE, auth.getString("optimizerInvestigation"))
        assertEquals("native", receipt.getJSONObject("proposal").getJSONObject("acquisition").getString("device"))
        assertTrue(NexusCorpusProtocol.same(unchanged, NexusLearningExperiment.settings("E07")))
        val resumed = request()
        NexusLearningExperiment.bind(resumed, receipt, writing = owner)
        assertTrue(NexusCorpusProtocol.same(auth, resumed.getJSONObject("authority")))
        for (different in listOf(selected.copy(job = UUID.randomUUID().toString()),
            selected.copy(binding = "f".repeat(64)), selected.copy(maximum = pin.maximumStorageBytes + 1),
            selected.copy(units = Long.MAX_VALUE), selected.copy(matrix = "other"))) {
            assertTrue(runCatching { NexusLearningExperiment.bind(request(), null, writing = different) }.isFailure)
        }
        assertThrows(NexusCreatorWriting.Invalid::class.java) {
            NexusLearningExperiment.bind(request(), receipt, writing = selected.copy(units = 18_000_000_000L))
        }
        assertThrows(NexusCreatorWriting.Invalid::class.java) {
            NexusLearningExperiment.bind(request(), null, campaign = JSONObject(), writing = selected)
        }
        val ordinary = request()
        NexusLearningExperiment.bind(ordinary, null, writing = owner)
        assertEquals(minOf(NexusCreatorSpans.STORAGE_LIMIT,16_000_000_000L + 64L * pin.maximumStorageBytes),
            ordinary.getJSONObject("authority").getLong("maximumSliceWork"))
        assertEquals(NexusTrainingAcceleration.MODE, ordinary.getJSONObject("authority").getString(NexusTrainingAcceleration.FIELD))
        assertTrue(NexusCorpusProtocol.same(unchanged, NexusLearningExperiment.settings("E07")))
        assertNull(NexusMatrixDeviceCheck.mode(ordinary.getJSONObject("authority")))
        assertFalse(ordinary.getJSONObject("authority").has("optimizerInvestigation"))
    }

    @Test fun ownerEditorProducesExactFourDocumentsAndUnchangedSevenStageEvidence() {
        val first = text.flatMap { it.trimEnd('\r', '\n').lines() }
        val second = first.toMutableList().apply {
            set(0, "Other brief")
            set(1, "Other response")
            set(7, "unknown")
        }
        val files = intake.authored(listOf(first, second))
        assertEquals(4, files.size)
        assertEquals("Décris la pluie.\nDes nuages arrivent.\nOther brief\nOther response", files[0])
        assertEquals(text[1] + "\n" + text[1], files[1])
        assertEquals(text[2] + "\nThe sky is grey.\nThe sky is blue.\nunknown", files[2])
        assertEquals(text[3] + "\n" + text[3], files[3])
        val bytes = files.map { it.toByteArray() }
        val actual = intake.inspect(refs, bytes, limits)
        assertEquals(2, actual.records)
        assertEquals(files.map { NexusCorpusProtocol.digest(it) }, actual.hashes)
        assertEquals(14, intake.request(asset(), refs, bytes, limits, actual).getJSONArray("samples").length())
        assertThrows(NexusCreatorWriting.Invalid::class.java) {
            intake.requireSame(actual, bytes.toMutableList().apply { set(2, raw[2]) })
        }
    }

    @Test fun ownerEditorNeverFillsMissingAnswersOrSilentlyRewritesInput() {
        val row = text.flatMap { it.trimEnd('\r', '\n').lines() }
        fun reject(rows: List<List<String>>) {
            assertThrows(NexusCreatorWriting.Invalid::class.java) { intake.authored(rows) }
        }
        reject(emptyList())
        reject(listOf(row.dropLast(1)))
        for ((i, value) in listOf(0 to "a\nb", 3 to row[2], 1 to row[4], 5 to "",
            7 to "Unknown", 9 to row[8], 10 to row[5])) {
            reject(listOf(row.toMutableList().apply { set(i, value) }))
        }
    }
    @Test fun extendedAlignedCourseRetainsEveryRoleAndWholeUnicodeField(){
        val example=text.flatMap{it.trimEnd('\r','\n').lines()}
        val long= "独立した観測 " + "文".repeat(130)
        val rows=List(9){i->example.toMutableList().apply{
            set(0,"Prompt $i");set(1,"$long $i");set(3,"Draft $i");set(4,"Revision $i")
        }}
        val documents=intake.authored(rows).map{it.toByteArray(Charsets.UTF_8)}
        val exact=intake.inspect(refs,documents,limits)
        assertEquals(9,exact.records);assertTrue(exact.extent>256)
        val q=intake.request(asset(),refs,documents,limits,exact)
        assertEquals(84,NexusGenesisWriting.terminal(q))
        assertEquals(63,q.getJSONArray("samples").length())
        val arch=q.getJSONObject("proposal").getJSONObject("architecture")
        assertEquals(exact.extent,arch.getJSONObject("programs").getJSONObject("language-realization")
            .getJSONObject("inputs").getJSONObject("tokens").getJSONArray("shape").getInt(1))
        val span=q.getJSONArray("samples").getJSONObject(2*9+8).getJSONObject("fields")
            .getJSONObject("targets").getJSONArray("values")
        val expected=(long+" 8").toByteArray(Charsets.UTF_8).map{(it.toInt() and 255)+8}
        assertEquals(expected,(0 until expected.size).map(span::getInt))
        assertEquals(2,span.getInt(expected.size))
        assertEquals(exact.job,NexusGenesisWriting.admit(q,false))
    }
    private fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }
    private fun values(page: JSONObject, field: String): List<Int> {
        val row = page.getJSONObject("fields").getJSONObject(field).getJSONArray("values")
        return (0 until row.length()).map { row.getInt(it) }
    }

    @Test fun exactStudyBytesAndAllSevenTrainingRolesReachTheSharedRequestGraphs() {
        val draft = request()
        val proposal = draft.getJSONObject("proposal")
        val arch = proposal.getJSONObject("architecture")
        val source = arch.getJSONObject("source")
        assertEquals(pin.binding, source.getString("approvalBinding"))
        assertEquals("initial-owned-acquisition", source.getString("purpose"))
        assertEquals(text[0], source.getJSONObject("ownedAssets").getJSONObject("initialWriting")
            .getJSONObject("studies").getString("language"))
        assertEquals(pin.hashes, strings(draft.getJSONObject("authority").getJSONArray("originals")))
        assertEquals(120, source.getJSONObject("parameterNames").length())
        val plan = proposal.getJSONObject("acquisition")
        assertEquals(28, plan.getInt("steps"))
        assertEquals(4, plan.getInt("checkpoint_every"))
        val stages = plan.getJSONArray("stages")
        val graphs = arch.getJSONObject("programs")
        val roles = listOf("discourse-plan","discourse-revision","language-realization","document-revision",
            "semantic-repair","duplex-semantic-parser","semantic-entailment")
        assertEquals(roles, (0 until stages.length()).map { stages.getJSONObject(it).getString("corpus") })
        assertEquals((roles + listOf("request-encoder","request-decoder")).toSet(), graphs.keys().asSequence().toSet())
        val reached = roles.flatMap { graphs.getJSONObject(it).getJSONObject("parameters").keys().asSequence().toList() }
        assertEquals(arch.getJSONObject("parameters").keys().asSequence().toSet(), reached.toSet())
        val pages = draft.getJSONArray("samples")
        assertEquals(7, pages.length())
        val expected = listOf(listOf(1), listOf(1), listOf(0,1), listOf(1,3), listOf(1,2,3), listOf(0,1), listOf(1,2))
        roles.forEachIndexed { index, role ->
            val page = pages.getJSONObject(index)
            assertEquals("stage-$index", page.getString("stage"))
            assertEquals(expected[index].map { pin.hashes[it] }.sorted(), strings(page.getJSONArray("evidence")))
            val inputs = graphs.getJSONObject(role).getJSONObject("inputs").keys().asSequence().toSet()
            assertEquals(inputs + (if (index == 6) "truth" else "targets"),
                page.getJSONObject("fields").keys().asSequence().toSet())
        }
        assertEquals(listOf(1), values(pages.getJSONObject(6), "truth"))
        val body = "Des nuages arrivent.".toByteArray().map { (it.toInt() and 255) + 8 }
        assertEquals(listOf(1) + body + 2, values(pages.getJSONObject(5), "source_text").take(body.size + 2))
        assertEquals(body + listOf(2, -100), values(pages.getJSONObject(2), "targets").take(body.size + 2))
        assertEquals(256, values(pages.getJSONObject(2), "targets").size)
    }

    @Test fun preflightIdentityBindsEveryOriginalReferenceRecipeAndLimitation() {
        val uuid = UUID.fromString(pin.job)
        assertEquals(4, uuid.version())
        assertEquals(2, uuid.variant())
        assertEquals(pin, intake.inspect(refs, raw.map { it.clone() }, limits))
        val moved = refs.toMutableList().apply { set(2, "different") }
        val changed = raw.toMutableList().apply { set(1, this[1] + byteArrayOf(10)) }
        assertNotEquals(pin, intake.inspect(moved, raw, limits))
        assertNotEquals(pin, intake.inspect(refs, changed, limits))
        assertNotEquals(pin, intake.inspect(refs, raw, "Other boundary"))
        assertThrows(IllegalArgumentException::class.java) { intake.requireSame(pin, changed) }
        assertThrows(IllegalArgumentException::class.java) { intake.request(asset(), refs, changed, limits, pin) }
        assertThrows(IllegalArgumentException::class.java) { intake.request(asset(), moved, raw, limits, pin) }
        assertThrows(IllegalArgumentException::class.java) { intake.request(asset(), refs, raw, limits, pin.copy(records=2)) }
        assertThrows(IllegalArgumentException::class.java) { intake.request(asset() + byteArrayOf(10), refs, raw, limits, pin) }
    }

    @Test fun unalignedOversizedOrMalformedObservationsDoNotBecomeSupervision() {
        fun reject(i: Int, bytes: ByteArray) {
            val changed = raw.toMutableList().apply { set(i, bytes) }
            assertThrows(NexusCreatorWriting.Invalid::class.java) { intake.inspect(refs, changed, limits) }
        }
        reject(0, text[0].repeat(2).toByteArray())
        reject(1, byteArrayOf(0xc3.toByte(), 10, 65, 10, 66))
        reject(1, raw[3])
        reject(0, "\ufeffFirst\nSecond".toByteArray())
        reject(0, "One\nOne".toByteArray())
        reject(0, "One\nTwo\n\n".toByteArray())
        reject(2, "A\nB\nprobably".toByteArray())
        reject(3, "Old\nNew\nNew".toByteArray())
        assertThrows(NexusCreatorWriting.Invalid::class.java) { intake.inspect(refs, raw, "\n") }
        assertThrows(NexusCreatorWriting.Invalid::class.java) { intake.inspect(refs, raw, "é".repeat(1025)) }
    }

    @Test fun maximumAlignedBankStagesReopensAndRejectsChangedPrivatePages() {
        val bank = text.map { source -> (0..3).joinToString("\n") { "$it. " + source.trimEnd() }.toByteArray() }
        val selected = intake.inspect(refs, bank, limits)
        assertEquals(4, selected.records)
        val root = File(folder.root, "spans")
        val spans = NexusCreatorSpans(root)
        val reviewed = intake.request(asset(), refs, bank, limits, selected)
        val stored = spans.stage(reviewed) {}
        NexusGenesisWriting.same(JSONObject(stored.toString()), JSONObject(reviewed.toString()))
        assertEquals(NexusCreatorSpans.SCHEMA, stored.getString("schema"))
        assertEquals(28, stored.getJSONArray("samples").length())
        assertEquals(28, NexusGenesisInput.terminal(stored, selected.job, "E07"))
        assertTrue(NexusCorpusProtocol.utf8(NexusCorpusProtocol.canonical(stored)).size < 1 shl 20)
        spans.recheck(stored)
        val id = stored.getJSONArray("samples").getJSONObject(0).getString("sampleSha256")
        File(root, "sample-$id.json").appendText(" ")
        assertThrows(IllegalArgumentException::class.java) { spans.recheck(stored) }
    }

    @Test fun privateJournalReopenDoesNotAcceptRetargetedPagesOrEvidence() {
        val original = request()
        val spans = NexusCreatorSpans(File(folder.root, "spans"))
        val stored = spans.stage(original) {}
        val reopened = JSONObject(NexusCorpusProtocol.canonical(stored))
        NexusGenesisWriting.same(reopened, original)
        for (tamper in listOf("label", "original", "graph", "binding")) {
            val alternate = request()
            val source = alternate.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            when (tamper) {
                "label" -> alternate.getJSONArray("samples").getJSONObject(6).getJSONObject("fields")
                    .getJSONObject("truth").getJSONArray("values").put(0, 0)
                "original" -> alternate.getJSONArray("samples").getJSONObject(0)
                    .getJSONArray("evidence").put(0, pin.hashes[0])
                "graph" -> alternate.getJSONObject("proposal").getJSONObject("architecture")
                    .getJSONObject("programs").remove("request-encoder")
                "binding" -> source.put("approvalBinding", NexusCorpusProtocol.digest("other consent"))
            }
            assertThrows(IllegalArgumentException::class.java) { NexusGenesisWriting.same(reopened, alternate) }
        }
    }

    @Test fun appLocalDocumentIdsCannotNameTreesRootVirtualPathsOrAlternateStreams() {
        assertTrue(NexusCreatorWriting.localDocumentId("primary:Documents/é.txt"))
        assertTrue(NexusCreatorWriting.localDocumentId("2FED-EA1B:Writing/1.txt"))
        for (invalid in listOf("raw:/data/x", "primary:", "primary:/a", "primary:.", "primary:b/../a",
                "primary:a//z", "primary:s:x", "primary:a\\b", "cloud:story.txt")) {
            assertFalse(invalid, NexusCreatorWriting.localDocumentId(invalid))
        }
    }
}
