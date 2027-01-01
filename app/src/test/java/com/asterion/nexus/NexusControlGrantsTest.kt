package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class NexusControlGrantsTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 1_800_000_000_000L
    private val owner = NexusControlGrants.OWNER
    private val character = ControlItem("1".repeat(64), "2".repeat(64), "3".repeat(64), 201, "K01", "private-pin")
    private val resource = ControlItem("4".repeat(64), "5".repeat(64), "6".repeat(64), 1024, "original", "private-account-pin")
    private val write = ControlWrite("project_1", """{"trustedKeys":{"fixture":["${"a".repeat(64)}"]}}""", 4096)
    private fun store() = NexusControlGrants(folder.root) { now }
    private fun read() = store().issueRead(owner, listOf(character, resource), now + 1000)
    private fun create() = store().issueWrite(owner, write, now + 1000)
    private fun row(token: String) = File(folder.root, "control-library-grants-v1/" + store().approvalId(token))
    private fun denied(code: String, action: () -> Unit) {
        assertEquals(code, assertThrows(ControlDenied::class.java) { action() }.code)
    }

    @Test fun reloadRetainsExactItemsButNoBearerOrBroadApprovals() {
        val scope = mutableListOf(character, resource)
        val token = store().issueRead(owner, scope, now + 1000)
        scope.clear()
        assertTrue(token.matches(Regex("[a-f0-9]{64}")))
        assertFalse(row(token).readText().contains(token))
        val fresh = store()
        val grant = fresh.approvals().single()
        assertEquals(fresh.approvalId(token), grant.id)
        assertNotEquals(token, grant.id)
        assertNull(grant.write)
        assertEquals(listOf(character, resource), fresh.list(owner, token))
        assertEquals(character, fresh.requireRead(owner, token, character.itemId, character.revision))
        assertEquals(resource, fresh.requireRead(owner, token, resource.itemId, resource.revision))
        assertFalse(grant.toString().contains("private-"))
        for (invalid in listOf("", "approved", "../outside", "0".repeat(64), grant.id)) {
            denied("NOT_APPROVED") { fresh.list(owner, invalid) }
        }
        denied("OUT_OF_SCOPE") { fresh.requireRead(owner, token, resource.sha256, resource.revision) }
        denied("REVISION_CHANGED") { fresh.requireRead(owner, token, character.itemId, resource.revision) }
    }

    @Test fun principalIsPinnedAtIssueAndEveryOperation() {
        val reader = read()
        val writer = create()
        for (other in listOf(owner.copy(packageName = "com.asterion.control.debug"),
            owner.copy(signerSha256 = "f".repeat(64)), owner.copy(signerSha256 = ""))) {
            denied("CALLER_MISMATCH") { store().issueRead(other, listOf(character), now + 1) }
            denied("CALLER_MISMATCH") { store().issueWrite(other, write, now + 1) }
            denied("CALLER_MISMATCH") { store().list(other, reader) }
            denied("CALLER_MISMATCH") { store().requireRead(other, reader, resource.itemId, resource.revision) }
            denied("CALLER_MISMATCH") { store().requireWrite(other, writer) }
            denied("CALLER_MISMATCH") { store().consumeWrite(other, writer, write) { fail() } }
        }
        assertEquals(2, store().approvals().size)
    }

    @Test fun revokingOwnerIdStopsExistingSessionsAndNewCallsOnlyForThatToken() {
        val token = read()
        val other = read()
        val alreadyOpen = store()
        fun nextChunk() = alreadyOpen.requireRead(owner, token, character.itemId, character.revision)
        assertEquals(character, nextChunk())
        store().revokeId(store().approvalId(token))
        store().revoke(token)
        denied("REVOKED") { nextChunk() }
        denied("REVOKED") { store().list(owner, token) }
        assertFalse(row(token).readText().contains("private-pin"))
        assertEquals(1, store().approvals().size)
        assertEquals(2, store().list(owner, other).size)
    }

    private fun reserve(token: String) = store().reserveRead(owner, token, character.itemId, character.revision)
    private fun handle(close: () -> Unit) = object : ControlRangeReader {
        override fun read(offset: Long, count: Int) = ByteArray(count)
        override fun close() = close.invoke()
    }

    @Test fun revokeReclaimsEveryIdleSlotWithoutClosingAnotherApproval() {
        fun approval() = store().issueRead(owner, listOf(character), now + 60_000)
        val first = approval()
        val second = approval()
        val retired = AtomicInteger()
        val kept = AtomicInteger()
        val idle = List(7) { reserve(first).also { it.attach(handle { retired.incrementAndGet() }) } }
        val other = reserve(second).also { it.attach(handle { kept.incrementAndGet() }) }
        try {
            denied("BUSY") { reserve(second) }
            store().revokeId(store().approvalId(first))
            assertEquals(7, retired.get())
            assertEquals(0, kept.get())
            for (proxy in idle) denied("REVOKED") { proxy.reader() }
            denied("REVOKED") { reserve(first) }
            assertArrayEquals(ByteArray(2), other.reader().read(0, 2))
            val fresh = List(7) { reserve(second) }
            try {
                denied("BUSY") { reserve(second) }
                idle.forEach { it.close() }
                denied("BUSY") { reserve(second) }
                assertEquals(7, retired.get())
            } finally { fresh.forEach { it.close() } }
        } finally {
            other.close()
            idle.forEach { it.close() }
        }
        assertEquals(1, kept.get())
    }

    @Test fun revokingWhileSourceIsOpeningRejectsAndClosesTheLateHandle() {
        val token = store().issueRead(owner, listOf(character), now + 60_000)
        val closed = AtomicInteger()
        reserve(token).use { lease ->
            store().revoke(token)
            denied("REVOKED") { lease.attach(handle { closed.incrementAndGet() }) }
            assertEquals(1, closed.get())
        }
        assertEquals(1, closed.get())
    }

    @Test fun expiryClosesIdleSourceEvenWithoutACallbackFromTheClient() {
        val token = store().issueRead(owner, listOf(character), now + 500)
        val closed = CountDownLatch(1)
        reserve(token).use { lease ->
            lease.attach(handle { closed.countDown() })
            assertTrue(closed.await(10, TimeUnit.SECONDS))
            denied("EXPIRED") { lease.reader() }
        }
    }

    @Test fun observedWallClockExpiryRetiresTheIdleResourceBeforeItsRelativeDeadline() {
        val token = store().issueRead(owner, listOf(character), now + 60_000L)
        val closed = CountDownLatch(1)
        reserve(token).use { lease ->
            lease.attach(handle { closed.countDown() })
            now += 60_000L
            assertTrue(store().approvals().isEmpty())
            denied("EXPIRED") { lease.reader() }
            assertTrue(closed.await(10, TimeUnit.SECONDS))
            now -= 10_000L
            denied("EXPIRED") { reserve(token) }
        }
    }

    @Test fun rejectedScopesNeverConsumeAnOpenSession() {
        val token = store().issueRead(owner, listOf(character), now + 60_000)
        val writer = create()
        repeat(10) {
            denied("READ_REQUIRED") { reserve(writer) }
            denied("OUT_OF_SCOPE") { store().reserveRead(owner, token, resource.itemId, resource.revision) }
            denied("REVISION_CHANGED") { store().reserveRead(owner, token, character.itemId, resource.revision) }
            denied("CALLER_MISMATCH") {
                store().reserveRead(owner.copy(signerSha256 = "f".repeat(64)), token, character.itemId, character.revision)
            }
        }
        reserve(token).use { assertEquals(character, it.item) }
    }

    @Test fun invalidLifetimeRollbackAndExactExpiryDenyAllPaths() {
        for (expires in listOf(now - 1, now, now + NexusControlGrants.MAX_AGE_MS + 1, Long.MAX_VALUE)) {
            denied("INVALID_EXPIRY") { store().issueRead(owner, listOf(character), expires) }
            denied("INVALID_EXPIRY") { store().issueWrite(owner, write, expires) }
        }
        val reader = read()
        val writer = create()
        val receipt = create()
        store().consumeWrite(owner, receipt, write) { true }
        now--
        denied("EXPIRED") { store().list(owner, reader) }
        now += 1001
        denied("EXPIRED") { store().list(owner, reader) }
        denied("EXPIRED") { store().requireWrite(owner, writer) }
        denied("EXPIRED") { store().consumeWrite(owner, writer, write) { fail() } }
        denied("EXPIRED") { store().requireReceipt(owner, receipt) }
        assertTrue(store().approvals().isEmpty())
    }

    @Test fun observedExpiryDoesNotReanimateAfterClockCorrection() {
        val reader = read()
        val writer = create()
        val spent = create()
        store().consumeWrite(owner, spent, write) { "done" }
        now += 1000
        denied("EXPIRED") { store().list(owner, reader) }
        assertTrue(store().approvals().isEmpty())
        now -= 500
        denied("EXPIRED") { store().list(owner, reader) }
        denied("EXPIRED") { store().requireWrite(owner, writer) }
        denied("EXPIRED") { store().requireReceipt(owner, spent) }
        assertFalse(row(reader).readText().contains("private-pin"))
        assertTrue(store().approvals().isEmpty())
    }

    @Test fun damagedRecordCannotHideOtherRevocableApprovals() {
        val damaged = read()
        val surviving = create()
        row(damaged).writeBytes(byteArrayOf(1))
        denied("STATE_UNAVAILABLE") { store().list(owner, damaged) }
        val visible = store().approvals().single()
        assertEquals(store().approvalId(surviving), visible.id)
        store().revokeId(visible.id)
        denied("REVOKED") { store().requireWrite(owner, surviving) }
        assertEquals(listOf(character, resource), store().list(owner, read()))
        denied("STATE_UNAVAILABLE") { store().list(owner, damaged) }
    }

    @Test fun invalidOrAmbiguousReadSelectorsAreNeverIssued() {
        val invalid = listOf(emptyList(), listOf(character, character.copy(revision = resource.revision)),
            List(65) { character }, listOf(character.copy(itemId = "*")), listOf(character.copy(sha256 = "x".repeat(64))),
            listOf(character.copy(revision = "")), listOf(character.copy(size = 199)),
            listOf(resource.copy(size = 0)), listOf(resource.copy(size = -1)),
            listOf(character.copy(sourcePin = "")), listOf(resource.copy(sourcePin = "é".repeat(2049))),
            listOf(character.copy(type = "E09")))
        for (scope in invalid) denied("INVALID_SCOPE") { store().issueRead(owner, scope, now + 1) }
        val extended=resource.copy(size=4L shl 30);val extendedToken=store().issueRead(owner,listOf(character,extended),now+1000);assertEquals(extended,store().requireRead(owner,extendedToken,extended.itemId,extended.revision))
        val largest = List(64) { resource.copy(itemId = it.toString(16).padStart(64, '0'), sourcePin = "x".repeat(4096)) }
        val token = store().issueRead(owner, largest, now + NexusControlGrants.MAX_AGE_MS)
        assertEquals(largest, store().list(owner, token))
    }

    @Test fun writerHasNoDiscoveryAndReaderHasNoWriteOrReceiptAuthority() {
        val reader = read()
        val writer = create()
        denied("WRITE_REQUIRED") { store().requireWrite(owner, reader) }
        denied("WRITE_REQUIRED") { store().consumeWrite(owner, reader, write) { fail() } }
        denied("WRITE_REQUIRED") { store().requireReceipt(owner, reader) }
        denied("READ_REQUIRED") { store().list(owner, writer) }
        denied("READ_REQUIRED") { store().requireRead(owner, writer, character.itemId, character.revision) }
        denied("NOT_COMMITTED") { store().requireReceipt(owner, writer) }
    }

    @Test fun destinationTrustAndByteBudgetCannotBeSubstituted() {
        val invalid = listOf(write.copy(projectId = "../other"), write.copy(projectId = "a/b"),
            write.copy(projectId = "a".repeat(65)), write.copy(projectId = ""), write.copy(maxBytes = 199),
            write.copy(maxBytes = -1), write.copy(requestPin="not-a-sha"), write.copy(trustJson = ""),
            write.copy(trustJson = "a".repeat(256 * 1024 + 1)))
        for (candidate in invalid) denied("INVALID_SCOPE") { store().issueWrite(owner, candidate, now + 1) }
        val writer = create()
        for (replacement in listOf(write.copy(projectId = "project_2"), write.copy(maxBytes = 8192),
            write.copy(trustJson = write.trustJson + " "))) {
            denied("OUT_OF_SCOPE") { store().consumeWrite(owner, writer, replacement) { fail() } }
        }
        assertEquals(write, store().requireWrite(owner, writer))
        store().revoke(writer)
        denied("REVOKED") { store().consumeWrite(owner, writer, write) { fail() } }
    }

    @Test fun oneCreateThenOnlyReceiptUntilOwnerRevokes() {
        val writer = create()
        assertEquals("done", store().consumeWrite(owner, writer, write) { "done" })
        assertTrue(store().approvals().single().consumed)
        assertEquals(write, store().requireReceipt(owner, writer))
        denied("CONSUMED") { store().consumeWrite(owner, writer, write) { fail() } }
        denied("CONSUMED") { store().requireWrite(owner, writer) }
        denied("READ_REQUIRED") { store().list(owner, writer) }
        denied("CALLER_MISMATCH") { store().requireReceipt(owner.copy(signerSha256 = "b".repeat(64)), writer) }
        store().revoke(writer)
        denied("REVOKED") { store().requireReceipt(owner, writer) }
    }

    @Test fun interruptedCommitDoesNotRestoreWriteRights() {
        val writer = create()
        assertThrows(IllegalStateException::class.java) {
            store().consumeWrite(owner, writer, write) { error("ambiguous create") }
        }
        denied("CONSUMED") { store().consumeWrite(owner, writer, write) { fail() } }
    }

    @Test fun concurrentCreatesAcrossStoreInstancesAdmitExactlyOneCommit() {
        val writer = create()
        val callbacks = AtomicInteger()
        val begin = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val runs = List(8) {
                pool.submit<String> {
                    begin.await()
                    try {
                        store().consumeWrite(owner, writer, write) { callbacks.incrementAndGet(); "OK" }
                    } catch (e: ControlDenied) { e.code }
                }
            }
            begin.countDown()
            val results = runs.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(1, results.count { it == "OK" })
            assertEquals(7, results.count { it == "CONSUMED" })
            assertEquals(1, callbacks.get())
        } finally { pool.shutdownNow() }
    }

    @Test fun swappedCorruptAndLinkedRecordsFailClosedWithoutOtherGrantFallback() {
        val reader = read()
        val writer = create()
        val target = row(reader)
        val original = target.readBytes()
        target.writeBytes(row(writer).readBytes())
        denied("STATE_UNAVAILABLE") { store().requireWrite(owner, reader) }
        target.writeBytes(original.copyOf(original.size - 1))
        denied("STATE_UNAVAILABLE") { store().list(owner, reader) }
        target.writeBytes(original.also { it[17] = (it[17].toInt() xor 1).toByte() })
        denied("STATE_UNAVAILABLE") { store().list(owner, reader) }
        Files.delete(target.toPath())
        Files.createSymbolicLink(target.toPath(), row(writer).toPath())
        denied("STATE_UNAVAILABLE") { store().list(owner, reader) }
        assertEquals(write, store().requireWrite(owner, writer))
    }

    @Test fun boundedRetentionNeverEvictsAnUnexpiredGrant() {
        val first = read()
        repeat(31) { create() }
        denied("GRANT_LIMIT") { read() }
        assertEquals(2, store().list(owner, first).size)
        now += 1000
        val fresh = read()
        assertEquals(1, store().approvals().size)
        assertEquals(2, store().list(owner, fresh).size)
        denied("NOT_APPROVED") { store().list(owner, first) }
    }
    @Test fun exactLargeWriteGrantPreservesRequestPinAcrossReopenAndConsumption(){
        val exact=write.copy(maxBytes=768L*1024*1024,requestPin="f".repeat(64))
        val token=store().issueWrite(owner,exact,now+1000)
        assertEquals(exact,store().requireWrite(owner,token))
        denied("OUT_OF_SCOPE"){store().consumeWrite(owner,token,exact.copy(requestPin="e".repeat(64))){fail()}}
        store().consumeWrite(owner,token,exact){}
        assertEquals(exact,store().requireReceipt(owner,token))
    }
    @Test fun exactReadyCommitMayRecoverConsumedGrantButCannotWidenIt(){
        val exact=write.copy(requestPin="f".repeat(64));val token=store().issueWrite(owner,exact,now+1000)
        assertThrows(IllegalStateException::class.java){store().finishExactWrite(owner,token,exact,exact.requestPin!!){error("interrupted commit")}}
        denied("CONSUMED"){store().requireWrite(owner,token)}
        denied("OUT_OF_SCOPE"){store().finishExactWrite(owner,token,exact,"e".repeat(64)){fail()}}
        assertEquals(7,store().finishExactWrite(owner,token,exact,exact.requestPin!!){7})
        assertEquals(exact,store().requireReceipt(owner,token))
        store().revoke(token)
        denied("REVOKED"){store().finishExactWrite(owner,token,exact,exact.requestPin!!){fail()}}
    }
}
