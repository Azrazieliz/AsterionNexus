package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class NexusControlArtifactStoreTest {
    private val store = NexusControlArtifactStore
    private val bytes = ByteArray(4096) { (it * 31).toByte() }
    private val sha = NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun body() = JSONObject().put("operationId", "b122c1a8-c240-4970-87fa-8f2d904d5575")
        .put("profile", "K01").put("namespace", "8f9da8df-0ddb-47d1-ae95-831bc3666373")
        .put("revision", "b".repeat(64)).put("bytes", bytes.size).put("sha256", sha)
    private fun parse(value: JSONObject) = NexusControlArtifactStore.Request.parse(value)
    private val q = parse(body())

    @Test fun noDestinationOrAuthorityInRequest() {
        for (key in listOf("destination","uri","path","account","collectionId","projectId","trustedKeys","edit","overwrite",
            "budget","work","read_bytes","memory_bytes","output_bytes","compute","tasks")) {
            assertThrows(ControlDenied::class.java) { parse(body().put(key, "x")) }
        }
        for (n in listOf<Any>("4096", 4096.25, 0, 199, Long.MIN_VALUE, true)) {
            assertThrows(ControlDenied::class.java) { parse(body().put("bytes", n)) }
        }
        for (k in listOf("namespace","operationId","revision","sha256","profile")) {
            assertThrows(ControlDenied::class.java) { parse(body().put(k, "../other")) }
        }
        assertThrows(ControlDenied::class.java) { parse(body().put("profile", "E09")) }
        for (i in 1..7) assertEquals("K0$i", parse(body().put("profile", "K0$i")).profile)
        val large=parse(body().put("bytes",768L*1024*1024));assertEquals(768L*1024*1024,large.bytes)
        assertNotEquals(q.pin(),large.pin())
    }

    // Neutral response vectors exercise the host gate, not a native signature.
    private fun observation(method: String): JSONObject {
        val exact = JSONObject().put("profile", q.profile).put("revision", q.revision).put("namespace", q.namespace)
        return when (method) {
            "capabilities" -> exact.put("protocol", "asterion.native/1").put("authority", "Authorized")
                .put("edit", false).put("tasks", false).put("compute", false)
            "inspect" -> exact.put("discovery", JSONObject())
            "verifyClosure" -> JSONObject().put("complete", true)
                .put("report", exact.put("authority", "authorized-for-observation").put("committedBytes", q.bytes)
                    .put("physicalBytes", q.bytes).put("ignoredTailBytes", 0).put("retainedLogicalRevision", false)
                    .put("mechanismsExecuted", false).put("signedManifestChunk", "c".repeat(64)))
                .put("closure", JSONObject().put("complete", true).put("closureDigest", "d".repeat(64)).put("chunks", 4))
                .put("semanticTables", JSONObject().put("objects", JSONObject().put("complete", true).put("entries", 3))
                    .put("mechanisms", JSONObject().put("complete", true).put("entries", 1)))
            "derivativeValidate" -> exact.put("state", "structurally-admissible").put("failures", JSONArray())
            else -> error("Unapproved action: " + method)
        }
    }

    private fun observe(change: (String, JSONObject) -> Unit = { _, _ -> }) {
        val calls = mutableListOf<String>()
        store.verifyHead(q, 100000L) { raw ->
            val request = JSONObject(raw)
            assertEquals(q.namespace, request.get("namespace"))
            assertEquals(q.revision, request.get("revision"))
            val method = request.getString("method")
            calls.add(method)
            if (method == "verifyClosure") {
                assertTrue(request.getBoolean("semanticTables"))
                assertEquals(100000L, request.getLong("maximumClosureBytes"))
            }
            observation(method).also { change(method, it) }.toString()
        }
        assertEquals(listOf("capabilities", "inspect", "verifyClosure", "derivativeValidate"), calls)
    }

    @Test fun requiresSignedReadOnlyLatestHeadAndCompleteClosure() {
        observe()
        for ((key, value) in listOf("authority" to "VerifiedOriginOnly", "revision" to "e".repeat(64),
            "namespace" to q.operationId, "profile" to "K06", "edit" to true, "tasks" to true, "compute" to true)) {
            assertThrows(IllegalArgumentException::class.java) {
                observe { method, row -> if (method == "capabilities") row.put(key, value) }
            }
        }
        for ((key, value) in listOf("committedBytes" to 1, "physicalBytes" to 4097, "ignoredTailBytes" to 1,
            "mechanismsExecuted" to true, "retainedLogicalRevision" to true, "authority" to "verified-origin-only")) {
            assertThrows(IllegalArgumentException::class.java) {
                observe { method, row -> if (method == "verifyClosure") row.getJSONObject("report").put(key, value) }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            observe { method, row -> if (method == "verifyClosure") row.getJSONObject("closure").put("complete", false) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            observe { method, row -> if (method == "verifyClosure") row.getJSONObject("semanticTables")
                .getJSONObject("mechanisms").put("entries", 0) }
        }
    }

    @Test fun incompleteOrPrivateDraftIsNotAnArtifact() {
        assertThrows(IllegalArgumentException::class.java) {
            observe { method, row -> if (method == "inspect") row.getJSONObject("discovery").put("privateClinicalDraft", true) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            observe { method, row -> if (method == "derivativeValidate") row.put("state", "incomplete") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            observe { method, row -> if (method == "derivativeValidate") row.getJSONArray("failures").put("missing") }
        }
    }

    @Test fun noClobberIncludingAliasesAndChangedBytes() {
        val root = Files.createTempDirectory("control-create-test").toFile().canonicalFile
        try {
            val stage = File(root, "input").apply { writeBytes(bytes) }
            val originals = File(root, "originals").apply { mkdir() }
            val dest = File(originals, sha)
            val unrelated = File(root, "unrelated").apply { writeText("unchanged") }
            Files.createSymbolicLink(dest.toPath(), unrelated.toPath())
            assertThrows(java.nio.file.FileAlreadyExistsException::class.java) { store.publishNew(stage, originals, q) }
            assertEquals("unchanged", unrelated.readText())
            Files.delete(dest.toPath())
            store.publishNew(stage, originals, q)
            Files.delete(stage.toPath())
            assertTrue(NexusOriginalStore.matches(dest, q.bytes, sha))
            stage.writeBytes(bytes)
            assertThrows(java.nio.file.FileAlreadyExistsException::class.java) { store.publishNew(stage, originals, q) }
            dest.writeBytes(bytes.reversedArray())
            assertFalse(NexusOriginalStore.matches(dest, q.bytes, sha))
            assertThrows(java.nio.file.FileAlreadyExistsException::class.java) { store.publishNew(stage, originals, q) }
            assertArrayEquals(bytes.reversedArray(), dest.readBytes())
        } finally { root.deleteRecursively() }
    }

    @Test fun concurrentCreatesPublishOnce() {
        val root = Files.createTempDirectory("control-create-race").toFile().canonicalFile
        val pool = Executors.newFixedThreadPool(2)
        try {
            val started = CountDownLatch(2)
            val originals = File(root, "originals")
            val jobs = (1..2).map { i ->
                pool.submit<Boolean> {
                    val stage = File(root, "input" + i).apply { writeBytes(bytes) }
                    started.countDown()
                    started.await()
                    try { store.publishNew(stage, originals, q); true }
                    catch (_: java.nio.file.FileAlreadyExistsException) { false }
                    finally { stage.delete() }
                }
            }
            assertEquals(1, jobs.count { it.get() })
            assertTrue(NexusOriginalStore.matches(File(originals, sha), q.bytes, sha))
        } finally { pool.shutdownNow(); root.deleteRecursively() }
    }
    @Test fun interruptedLinkRecoveryOnlyAdoptsExactReadyInode(){
        val root=Files.createTempDirectory("control-ready-recovery").toFile().canonicalFile
        try{
            val ready=File(root,"verified.ready").apply{writeBytes(bytes)}
            val originals=File(root,"originals").apply{mkdir()}
            val dest=File(originals,sha)
            store.publishNew(ready,originals,q)
            assertTrue(Files.isSameFile(ready.toPath(),dest.toPath()))
            store.publishRecoverable(ready,originals,q)
            val lookalike=File(root,"different.ready").apply{writeBytes(bytes)}
            assertThrows(IllegalArgumentException::class.java){store.publishRecoverable(lookalike,originals,q)}
            dest.writeBytes(bytes.reversedArray())
            assertThrows(IllegalArgumentException::class.java){store.publishRecoverable(ready,originals,q)}
            assertArrayEquals(bytes.reversedArray(),dest.readBytes())
        }finally{root.deleteRecursively()}
    }
}
