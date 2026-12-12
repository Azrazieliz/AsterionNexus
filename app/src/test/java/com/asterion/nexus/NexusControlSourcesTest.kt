package com.asterion.nexus

import com.asterion.nexus.NexusControlSources.Failure
import com.asterion.nexus.NexusControlSources.Pin
import com.asterion.nexus.NexusControlSources.Session
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Neutral source tests exercise receipt selection and the actual range
 * reader. Neither a synthetic receipt nor a byte buffer proves native signing. */
class NexusControlSourcesTest {
    @get:Rule val folder = TemporaryFolder()
    private val source = NexusControlSources
    private val p = NexusCorpusProtocol
    private val owner = "7e46f9c8-1ba1-4fe7-8669-e3b6b0900a86"
    private val block = NexusControlSources.MAX_READ
    private val bytes = ByteArray(2 * block + 109) { (it * 31 + it / 257).toByte() }
    private val sha = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun receipt(): JSONObject {
        val trust = JSONObject().put("trustedKeys", JSONObject().put(owner, JSONArray().put(p.digest("key"))))
        val binding = JSONObject().put("publicTrustSha256", p.digest(trust)).put("previous", JSONObject.NULL)
        return JSONObject().put("schema", "nexus.first-file-receipt/1").put("profile", "K01")
            .put("key", p.digest(owner)).put("namespace", owner).put("revision", p.digest("revision"))
            .put("bytes", bytes.size).put("sha256", sha).put("trust", trust).put("binding", binding)
            .put("closureDigest", p.digest("closure")).put("manifestChunk", p.digest("manifest"))
            .put("published", false).put("qualityAccepted", false)
    }
    private val pin = source.candidate(receipt())
    private fun original(id: Long = 73) = Pin(NexusRegisteredSource.revision(id, sha, pin.bytes), "original",
        pin.bytes, sha, "image/png", "owner-only.png", id.toString(), p.digest("account:source:origin"), pin)
    private fun refused(code: String, action: () -> Unit) {
        try {
            action()
            fail("Expected " + code)
        } catch (e: Failure) { assertEquals(code, e.code) }
    }
    private fun file() = folder.newFile().also { it.writeBytes(bytes) }

    @Test fun onlyExactFirstCharacterReceiptsAreOwnerPickerHints() {
        val changes = listOf<(JSONObject) -> Unit>(
            { it.put("profile", "K02") }, { it.put("profile", "E09") }, { it.put("incomplete", true) },
            { it.put("key", p.digest("wrong owner")) }, { it.put("published", true) },
            { it.put("qualityAccepted", true) }, { it.put("bytes", "1200") }, { it.put("bytes", 199) },
            { it.put("bytes", source.MAX_BYTES + 1) }, { it.put("sha256", "not a digest") },
            { it.getJSONObject("binding").put("previous", JSONObject()) },
            { it.getJSONObject("trust").getJSONObject("trustedKeys").getJSONArray(owner).put(0, p.digest("new")) }
        )
        for (change in changes) assertTrue(runCatching { source.candidate(receipt().also(change)) }.isFailure)
        val changed = source.candidate(receipt().put("manifestChunk", p.digest("other")))
        assertEquals(pin.itemId, changed.itemId)
        assertNotEquals(pin, changed)
    }

    @Test fun privatePinsRoundTripButDescriptorsNeverContainLocatorsOrTrust() {
        for (item in listOf(pin, original())) {
            assertEquals(item, source.parse(JSONObject(item.json().toString())))
            val public = item.descriptor()
            for (privateKey in listOf("label", "locator", "anchor", "trust", "parent", "key", "account", "uri"))
                assertFalse(public.has(privateKey))
            assertFalse(public.toString().contains(item.anchor))
            assertFalse(public.toString().contains(item.label))
            refused("OUT_OF_SCOPE") { source.parse(public) }
        }
        assertEquals(pin.itemId, original().descriptor().getString("parentItemId"))
        assertEquals(pin.revision, original().descriptor().getString("parentRevision"))
        assertNotEquals(original(73).itemId, original(74).itemId)
        assertNotEquals(original(73).revision, original(74).revision)
    }

    @Test fun originalCannotBeUnparentedOrRelocatedByDigest() {
        val offered = original()
        for (field in listOf("itemId", "parentItemId", "parentRevision", "revision", "sha256", "locator"))
            refused("OUT_OF_SCOPE") { source.parse(offered.json().put(field, p.digest("foreign"))) }
        refused("OUT_OF_SCOPE") { source.parse(offered.json().apply { remove("parent") }) }
        refused("OUT_OF_SCOPE") { source.parse(offered.json().put("parent", offered.json())) }
        refused("OUT_OF_SCOPE") { source.parse(offered.json().put("uri", "content://other")) }
        refused("OUT_OF_SCOPE") { source.parse(offered.json().put("bytes", pin.bytes.toDouble())) }
        refused("OUT_OF_SCOPE") { source.parse(offered.json().put("locator", "74")) }
    }

    @Test fun arbitraryRangesReopenExactBytesAcrossFullAndFinalBlocks() {
        val original = file()
        for (item in listOf(pin, original())) Session.open(original.inputStream(), item, {}, {}).use { session ->
            for ((offset, count) in listOf(0 to 1, 0 to block, 149 to block, block - 1 to 5,
                block to block, 2 * block - 9 to 118, bytes.lastIndex to 1, 19 to 1)) {
                assertArrayEquals(bytes.copyOfRange(offset, offset + count), session.read(offset.toLong(), count))
            }
        }
    }

    @Test fun noPartialOrUnboundedReadsAndNoLongWraparound() {
        val original = file()
        for ((offset, count) in listOf(-1L to 1, 0L to 0, 0L to -1, 0L to block + 1, pin.bytes to 1,
            pin.bytes - 2 to 3, Long.MAX_VALUE to 8, Long.MIN_VALUE to Int.MAX_VALUE)) {
            Session.open(original.inputStream(), pin, {}, {}).use { session ->
                refused("OUT_OF_SCOPE") { session.read(offset, count) }
                refused("REVOKED") { session.read(0, 1) }
            }
        }
    }

    @Test fun alteredDigestLengthAndExtraTailRejectBeforeAnyRange() {
        val original = file()
        for (wrong in listOf(pin.copy(sha256 = p.digest("not this document")),
            pin.copy(bytes = pin.bytes + 1), pin.copy(bytes = pin.bytes - 1))) {
            val stream = original.inputStream()
            refused("STALE") { Session.open(stream, wrong, {}, {}) }
            assertFalse(stream.channel.isOpen)
        }
    }

    @Test fun sameLengthMutationInRequestedBlockCannotLeakEvenAnUnchangedByte() {
        val original = file()
        Session.open(original.inputStream(), pin, {}, {}).use { session ->
            RandomAccessFile(original, "rw").use { out ->
                out.seek(block + 100L)
                out.write(bytes[block + 100].toInt() xor 1)
            }
            refused("STALE") { session.read(block - 1L, 2) }
            refused("REVOKED") { session.read(0, 1) }
        }
    }

    @Test fun grantRecheckedBeforeAndAfterReadingAndFailureClosesDescriptor() {
        var approved = true
        var checks = 0
        val stream = file().inputStream()
        val session = Session.open(stream, pin, { if (!approved) throw Failure("REVOKED") },
            { if (++checks == 3) approved = false })
        refused("REVOKED") { session.read(0, 16) }
        assertEquals(3, checks)
        assertFalse(stream.channel.isOpen)
    }

    @Test fun authorityFailureDuringSealIsNotMaskedAsSourceIo() {
        val stream = file().inputStream()
        var count = 0
        val failure = SecurityException("lease expired")
        val actual = runCatching { Session.open(stream, pin, { if (++count == 2) throw failure }, {}) }
        assertSame(failure, actual.exceptionOrNull())
        assertFalse(stream.channel.isOpen)
    }

    @Test fun missingUnreadableRevokedAndStaleRowsAreDistinctOnActiveSessions() {
        for (reason in listOf("MISSING", "UNREADABLE", "REVOKED", "STALE", "OUT_OF_SCOPE")) {
            var valid = true
            val stream = file().inputStream()
            val active = Session.open(stream, original(), {}, { if (!valid) throw Failure(reason) })
            valid = false
            refused(reason) { active.read(0, 16) }
            assertFalse(stream.channel.isOpen)
        }
    }

    @Test fun providerBindsExactParentAndRevokesAnActiveOriginalWithoutAHashFallback() {
        // Private temporary store, neutral bytes, no Android identity or device grant.
        val grants = NexusControlGrants(folder.newFolder()) { 100L }
        val principal = NexusControlGrants.OWNER
        fun row(p: Pin) = ControlItem(p.itemId, p.revision, p.sha256, p.bytes, p.type, p.json().toString())
        val linked = original()
        val token = grants.issueRead(principal, listOf(row(pin), row(linked)), 200L)
        fun authorize() {
            val item = grants.requireRead(principal, token, linked.itemId, linked.revision)
            val actual = NexusControlLibraryProvider.matched(item)
            NexusControlLibraryProvider.requireParent(actual) { id, revision ->
                grants.requireRead(principal, token, id, revision)
            }
        }
        fun denied(code: String, action: () -> Unit) {
            assertEquals(code, assertThrows(ControlDenied::class.java) { action() }.code)
        }
        denied("OUT_OF_SCOPE") {
            grants.requireRead(principal, token, original(74).itemId, linked.revision)
        }
        denied("STALE") { NexusControlLibraryProvider.matched(row(linked).copy(sourcePin = original(74).json().toString())) }
        denied("OUT_OF_SCOPE") {
            NexusControlLibraryProvider.requireParent(linked) { _, _ -> row(pin.copy(anchor = p.digest("different trust"))) }
        }
        val stream = file().inputStream()
        Session.open(stream, linked, ::authorize, {}).use { session ->
            assertArrayEquals(bytes.copyOfRange(2, 12), session.read(2, 10))
            grants.revoke(token)
            denied("REVOKED") { session.read(2, 10) }
            assertFalse(stream.channel.isOpen)
            denied("REVOKED", ::authorize)
        }
    }
}
