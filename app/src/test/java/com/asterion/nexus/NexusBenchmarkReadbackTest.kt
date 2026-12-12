package com.asterion.nexus

import java.io.File
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Only host admission and display rules. These synthetic counters do not
 * represent a device measurement or substitute for archive verification. */
class NexusBenchmarkReadbackTest {
    private val p = NexusCorpusProtocol
    private fun trial(revision: String = "a", seed: String = "b", input: String = "x",
                      namespace: String = "1", mechanism: String = "test"): NexusBaselineBenchmark.Trial {
        val pin = JSONObject().put("profile","E08").put("namespace",namespace)
            .put("revision",revision.repeat(64)).put("candidateSha256",p.digest("file:" + revision))
        val operation = "identify"
        val file = NexusInitialBaselines.Original(pin, File("not-opened"), mapOf(operation to mechanism))
        val plan = NexusInitialBaselines.Plan("not read", p.digest("roster:" + revision),
            NexusNativeTaskOptions.Admission(JSONObject(), JSONObject(), 1L), emptyList(), false)
        val cohort = NexusInitialBaselines.Collection(plan, listOf(file))
        val frozen = JSONObject(NexusBaselineBenchmark.template(cohort, file, operation))
            .put("seed",seed.repeat(64)).put("inputs",JSONObject().put("identity",input))
        return NexusBaselineBenchmark.select(cohort, frozen)
    }
    private fun report(t: NexusBaselineBenchmark.Trial) = JSONObject()
        .put("manifestSha256",t.manifest).put("caseSha256",t.caseHash).put("operation",t.operation)
        .put("mechanism",t.mechanism).put("seed",t.seed).put("source",t.original.pin)
        .put("authority","local host integrity only").put("qualityAccepted",false)
        .put("openingPolicySha256",p.digest("policy"))
        .put("trainingAuthorized",false).put("promoted",false)
        .put("requestSha256",p.digest("request")).put("responseSha256",p.digest("response"))
        .put("clock",NexusBenchmarkReadback.CLOCK).put("elapsedNanos",90).put("responseBytes",320L)
        .put("budget", JSONObject().put("work",38).put("readBytes",70).put("outputBytes",110).put("branches",2))
        .put("receipt", JSONObject().put("fuel",11).put("hostWork",24).put("readBytes",51))
        .put("limits", JSONObject().put("work",1000).put("read_bytes",100).put("output_bytes",4096)
            .put("memory_bytes",4096).put("depth",128).put("branches",64))
    private fun reading(t: NexusBaselineBenchmark.Trial) = NexusBenchmarkReadback.from(t,report(t))

    @Test fun frozenCaseRecoveryRejectsPartialOversizedReplacedAndMalformedBytes() {
        val text = "語".repeat(22000)
        val bytes = p.utf8(text)
        val sha = p.digest(text)
        fun source(data: ByteArray, length: Long = data.size.toLong()) =
            DataInputStream(ByteBuffer.allocate(8 + data.size).putLong(length).put(data).array().inputStream())
        assertEquals(text, NexusBenchmarkArchive.frozenCase(source(bytes), sha) {})
        for (invalid in listOf(source(bytes, -1),source(bytes, 0),source(bytes, 1024L * 1024 + 1),
            source(bytes, bytes.size + 1L),source(bytes, bytes.size - 1L),source(p.utf8("different"))))
            assertTrue(runCatching { NexusBenchmarkArchive.frozenCase(invalid, sha) {} }.isFailure)
        val malformed = byteArrayOf(0xc3.toByte(), 0x28)
        val malformedHash = p.hex(MessageDigest.getInstance("SHA-256").digest(malformed))
        assertTrue(runCatching { NexusBenchmarkArchive.frozenCase(source(malformed), malformedHash) {} }.isFailure)
        var calls = 0
        assertTrue(runCatching { NexusBenchmarkArchive.frozenCase(source(bytes), sha) {
            if (++calls == 2) error("stop")
        } }.isFailure)
    }

    @Test fun invocationRequestAndLimitsDoNotShareACounter() {
        val shown = reading(trial())
        assertEquals(35L, shown.invocationWork)
        assertEquals(38L, shown.requestWork)
        assertEquals(1000L, shown.workLimit)
        assertEquals(51L, shown.invocationReads)
        assertEquals(70L, shown.requestReads)
    }
    @Test fun compareOnlyDistinctRevisionsOnTheExactWorkload() {
        val a = reading(trial())
        val b = trial("c")
        assertNull(a.mismatch(reading(b)))
        for (different in listOf(trial(), trial("c", seed = "f"), trial("c", input = "y"),
            trial("c", namespace = "other"), trial("c", mechanism = "foreign")))
            assertNotNull(a.mismatch(reading(different)))
        for (name in listOf("work","memory_bytes","read_bytes","output_bytes","depth","branches")) {
            val changed = report(b)
            changed.getJSONObject("limits").put(name, 65536)
            assertNotNull(a.mismatch(NexusBenchmarkReadback.from(b, changed)))
        }
    }
    @Test fun compareOnlyKnownEquivalentOpeningPoliciesWithoutRetainingPaths() {
        val a = reading(trial())
        val b = trial("c")
        val earlier = report(b).apply { remove("openingPolicySha256") }
        val historical = NexusBenchmarkReadback.from(b,earlier)
        assertEquals(35L,historical.invocationWork)
        assertNotNull(a.mismatch(historical))
        assertNotNull(a.mismatch(NexusBenchmarkReadback.from(b,report(b).put("openingPolicySha256",p.digest("different")))))
        val admission = NexusNativeTaskOptions.Admission(JSONObject(),NexusNativeTaskOptions.defaultResources(),1L)
        val options = JSONObject().put("budget", NexusNativeTaskOptions.sessionBudget(admission))
        val scratch = JSONObject().put("directory","private/a").put("maximumStorageBytes",4194304).put("maximumWriteBytes",1048576)
        options.put("inferenceScratch",scratch)
        val first = NexusBenchmarkReadback.openingPolicy(options,admission)
        scratch.put("directory","private/b")
        assertEquals(first,NexusBenchmarkReadback.openingPolicy(options,admission))
        scratch.put("maximumStorageBytes",3145728)
        assertNotEquals(first,NexusBenchmarkReadback.openingPolicy(options,admission))
        scratch.put("maximumStorageBytes",4194304)
        options.put("accelerationQualifications",JSONObject().put("issuer","new"))
        assertNotEquals(first,NexusBenchmarkReadback.openingPolicy(options,admission))
    }

    @Test fun staleCounterScopeForgedClaimsAndArithmeticOverflowCannotBecomeMetrics() {
        val a = trial()
        fun reject(change:(JSONObject)->Unit) {
            val row=report(a)
            change(row)
            assertTrue(runCatching { NexusBenchmarkReadback.from(a,row) }.isFailure)
        }
        reject { it.getJSONObject("receipt").put("fuel",15) }
        reject { it.getJSONObject("receipt").put("hostWork",Long.MAX_VALUE) }
        reject { it.getJSONObject("receipt").put("readBytes",71) }
        reject { it.getJSONObject("budget").put("readBytes",101) }
        reject { it.getJSONObject("limits").remove("memory_bytes") }
        reject { it.put("elapsedNanos",0.5) }
        reject { it.put("responseBytes",4097) }
        for (name in listOf("qualityAccepted","trainingAuthorized","promoted"))
            reject { it.put(name,true) }
        for (name in listOf("manifestSha256","seed","caseSha256","clock","authority","mechanism","operation"))
            reject { it.put(name,"other") }
    }
}
