package com.asterion.nexus

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Wire-only vector shared with the host packer, never a native file fixture. */
class NexusExecutableStreamTest {
    private val reader = NexusExecutableStream
    private val p = NexusCorpusProtocol
    private val names = (1..7).map { "K0$it" } + reader.roles
    private val packPin = "4408961a4ca23d21ae3693b7275bec5f5499a4811d0bbdc43abdae178d1a9603"
    private val manifestPin = "6cc9517b60ec02c317ef2c29680d8610e66849d8953cca886a34e42f3fea27f0"
    private fun data(name: String) = name.repeat(120).toByteArray(Charsets.US_ASCII)
    private fun hash(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private val roster = p.canonical(JSONObject().put("schema","asterion.initial-owned-baselines/1")
        .put("files", JSONArray(names.mapIndexed { i, role ->
            JSONObject().put("namespace", "de305d54-75b4-431b-adb2-" + (i+1).toString(16).padStart(12, '0'))
                .put("profile", role).put("revision", "1".repeat(64)).put("manifestChunk", "2".repeat(64))
                .put("closureDigest", "3".repeat(64)).put("candidateSha256", hash(data(role)))
        }))).replace("\\/", "/")
    private val wire = ByteArrayOutputStream().also { out ->
        DataOutputStream(out).use { writer ->
            writer.writeBytes("NEXEXE01")
            writer.writeInt(roster.length)
            writer.writeBytes(roster)
            reader.roles.forEach { writer.writeLong(data(it).size.toLong()); writer.write(data(it)) }
        }
    }.toByteArray()
    private fun receive(dir: File, bytes: ByteArray = wire, max: Long = wire.size.toLong(),
                        pin: String = packPin, manifest: String = manifestPin,
                        check: () -> Unit = {}): String = reader.receive(bytes.inputStream(), dir, max, pin,
        manifest, { checked ->
            assertEquals(roster, checked)
            val rows = JSONObject(checked).getJSONArray("files")
            (7 until rows.length()).map { rows.getJSONObject(it).getString("candidateSha256") }
        }, check, {})

    private fun workspace(action: (File) -> Unit) {
        val root = Files.createTempDirectory("executable-stream").toFile()
        try { action(root) } finally { root.deleteRecursively() }
    }

    @Test fun exactCrossLanguageVectorAndNoKnowledgePayloads() = workspace { root ->
        assertEquals(9749, wire.size)
        assertEquals(manifestPin, p.digest(roster))
        assertEquals(packPin, hash(wire))
        assertEquals(roster, receive(root))
        assertEquals(reader.roles.map { "$it.asterion" }.toSet(), root.list()!!.toSet())
        reader.roles.forEach { assertArrayEquals(data(it), File(root, "$it.asterion").readBytes()) }
    }

    @Test fun rejectDamageBeforePublicationEvenWithRepinnedEnvelope() {
        val crc = 12 + roster.length
        val samples = listOf(
            wire.clone().also { it[0] = 0 },
            wire.clone().also { ByteBuffer.wrap(it).putInt(8, 65537) },
            wire.clone().also { ByteBuffer.wrap(it).putLong(crc, Long.MAX_VALUE) },
            wire.clone().also { ByteBuffer.wrap(it).putLong(crc, -1) },
            wire.clone().also { it[it.lastIndex] = 0 },
            wire.copyOf(wire.lastIndex), wire + byteArrayOf(42)
        )
        for (invalid in samples) workspace { root ->
            val bad = runCatching { receive(root, invalid, invalid.size.toLong(), hash(invalid)) }
            assertTrue(bad.isFailure)
        }
        workspace { assertTrue(runCatching { receive(it, pin = "f".repeat(64)) }.isFailure) }
        workspace { assertTrue(runCatching { receive(it, manifest = "f".repeat(64)) }.isFailure) }
        workspace { assertTrue(runCatching { receive(it, max = wire.size - 1L) }.isFailure) }
    }

    @Test fun interruptionRejectionAndIdempotentCommit() = workspace { root ->
        val target = File(root, packPin)
        val pending = File(root, ".$packPin.incoming")
        fun stage(check: () -> Unit, finish: (File) -> Unit) = reader.publish(root, packPin, {}, check,
            { "reopened" }) { dir ->
                receive(dir, check = check)
                finish(dir)
                "published"
            }
        var budget = 10
        assertTrue(runCatching { stage({ require(--budget > 0) }, {}) }.isFailure)
        assertFalse(target.exists()); assertFalse(pending.exists())
        assertTrue(runCatching { stage({}) { error("native reopen denied") } }.isFailure)
        assertFalse(target.exists()); assertFalse(pending.exists())
        assertTrue(runCatching { stage({}, {}) }.isFailure)
        assertFalse(target.exists()); assertFalse(pending.exists())
        assertTrue(pending.mkdir())
        File(pending, "E01.asterion").writeBytes(byteArrayOf(1))
        assertEquals("published", stage({}) { dir ->
            assertFalse(target.exists())
            for (name in listOf("grant.json", "manifest.json", "receipt.json"))
                reader.save(File(dir, name)) { it.write(1) }
        })
        assertEquals("reopened", stage({}) { error("replaced existing pack") })
        assertTrue(target.isDirectory); assertFalse(pending.exists())
        assertArrayEquals(data("E01"), File(target, "E01.asterion").readBytes())
    }
}
