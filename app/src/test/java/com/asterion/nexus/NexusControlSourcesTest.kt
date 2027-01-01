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

    @Test fun portableRevisionGrantCannotBeMixedOrReinterpreted(){
        val ns="b9bd433b-9211-4746-856b-d11247350ade"
        val binding=NexusPrivateReviewSource.Binding("knowledge",sha,ns,"K02",p.digest("revision"),sha,bytes.size.toLong())
        val origin=NexusControlPortableRevision.Origin(binding,"860fb910-0796-4f41-81f0-282e1a632003",p.digest("closure"))
        val exported=Pin(binding.revision,"native.K02",bytes.size.toLong(),sha,NexusAsterionPackage.MIME,"fixture",origin.locator,p.digest("manifest"),portable=origin)
        assertEquals(exported,source.parse(exported.json()));assertFalse(exported.descriptor().has("portable"))
        assertThrows(IllegalArgumentException::class.java){exported.copy(type="native.E01")}
        val item=ControlItem(exported.itemId,exported.revision,exported.sha256,exported.bytes,exported.type,exported.json().toString())
        val character=ControlItem(pin.itemId,pin.revision,pin.sha256,pin.bytes,pin.type,pin.json().toString())
        val grants=NexusControlGrants(folder.root);val expiry=System.currentTimeMillis()+60000
        val token=grants.issueRead(NexusControlGrants.OWNER,listOf(item),expiry)
        assertThrows(ControlDenied::class.java){grants.issueRead(NexusControlGrants.OWNER,listOf(item,character),expiry)}
        assertEquals(item,grants.requireRead(NexusControlGrants.OWNER,token,item.itemId,item.revision))
        grants.revoke(token)
    }

    @Test fun independentlySelectedOriginalDoesNotClaimCharacterOrBroadScope(){
        val direct=Pin(NexusRegisteredSource.revision(73,sha,pin.bytes),"library.original",pin.bytes,sha,"image/png","fixture.png","73",p.digest("origin"))
        assertEquals(direct,source.parse(direct.json()))
        assertFalse(direct.descriptor().has("parentItemId"));assertFalse(direct.descriptor().has("locator"))
        assertNotEquals(original().itemId,direct.itemId)
        assertThrows(IllegalArgumentException::class.java){direct.copy(parent=pin)}
        val item=ControlItem(direct.itemId,direct.revision,direct.sha256,direct.bytes,direct.type,direct.json().toString())
        val character=ControlItem(pin.itemId,pin.revision,pin.sha256,pin.bytes,pin.type,pin.json().toString())
        val grants=NexusControlGrants(folder.root);val expiry=System.currentTimeMillis()+60000
        val token=grants.issueRead(NexusControlGrants.OWNER,listOf(item),expiry)
        assertEquals(item,grants.requireRead(NexusControlGrants.OWNER,token,item.itemId,item.revision))
        assertThrows(ControlDenied::class.java){grants.issueRead(NexusControlGrants.OWNER,listOf(item,character),expiry)}
        Session.open(file().inputStream(),direct,{},{}).use{assertArrayEquals(bytes.copyOfRange(2,27),it.read(2,25))}
        grants.revoke(token)
        assertThrows(ControlDenied::class.java){grants.requireRead(NexusControlGrants.OWNER,token,item.itemId,item.revision)}
    }

    @Test fun compactAuthenticatedBlockIndexReusesVerifiedSourceWithoutPrematureWholeRead(){
        val selected=file();val cache=folder.newFolder("verified-index");val exact=original()
        class Counting(file:java.io.File):java.io.FileInputStream(file){
            var loaded=0L
            override fun read(b:ByteArray,off:Int,len:Int):Int=super.read(b,off,len).also{if(it>0)loaded+=it}
        }
        val first=Counting(selected)
        Session.open(first,exact,{},cache,{}).use{assertEquals(bytes.size.toLong(),first.loaded)}
        val index=cache.listFiles()!!.single();assertEquals(NexusControlBlockIndex.storage(bytes.size.toLong()),index.length())
        val reopened=Counting(selected)
        Session.open(reopened,exact,{},cache,{}).use{reader->
            assertEquals(0L,reopened.loaded)
            assertArrayEquals(bytes.copyOfRange(4,29),reader.read(4,25));assertEquals(block.toLong(),reopened.loaded)
            RandomAccessFile(selected,"rw").use{edit->edit.seek(block.toLong()+7);edit.write((bytes[block+7].toInt() xor 1) and 255)}
            refused("STALE"){reader.read(block.toLong()+7,1)}
        }
        // A corrupt cache never authorizes altered original bytes. A newly
        // sealed valid original repairs the index without an extra copy.
        selected.writeBytes(bytes)
        RandomAccessFile(index,"rw").use{edit->edit.seek(index.length()-1);val value=edit.read();edit.seek(index.length()-1);edit.write(value xor 1)}
        val repaired=Counting(selected)
        Session.open(repaired,exact,{},cache,{}).use{assertEquals(bytes.size.toLong(),repaired.loaded)}
        val final=Counting(selected)
        Session.open(final,exact,{},cache,{}).use{assertEquals(0L,final.loaded);assertArrayEquals(bytes.copyOfRange(bytes.size-10,bytes.size),it.read(bytes.size.toLong()-10,10))}
    }

    @Test fun inspectionScalesWithExactExtentAndKeepsBoundedWorkingMemory() {
        val maximum=Long.MAX_VALUE
        for(size in listOf(200L,1_000_000L,12_500_000L))assertNull(source.inspectionBudget(size,maximum))
        for(size in listOf(12_500_001L,31_767_000L,128L shl 20,512L shl 20,4L shl 30,maximum)){
            val b=requireNotNull(source.inspectionBudget(size,maximum))
            assertEquals(setOf("work","read_bytes","memory_bytes","output_bytes","depth","branches"),b.keys().asSequence().toSet())
            assertEquals(if(size>Long.MAX_VALUE/8)Long.MAX_VALUE else size*8,b.getLong("work"))
            assertEquals((if(size>Long.MAX_VALUE/2)Long.MAX_VALUE else size*2).coerceAtLeast(64L shl 20),b.getLong("read_bytes"))
            assertEquals(128L shl 20,b.getLong("memory_bytes"));assertEquals(16L shl 20,b.getLong("output_bytes"))
            assertEquals(128,b.getInt("depth"));assertEquals(100_000,b.getInt("branches"))
        }
        for(size in listOf(0L,199L,Long.MIN_VALUE))assertThrows(IllegalArgumentException::class.java){source.inspectionBudget(size,maximum)}
        assertThrows(IllegalArgumentException::class.java){source.inspectionBudget((32L shl 20)+1,32L shl 20)}
        val large=pin.copy(bytes=4L shl 30);assertEquals(4L shl 30,source.parse(large.json()).bytes)
        assertEquals(65536L,NexusControlBlockIndex.count(4L shl 30));assertTrue(NexusControlBlockIndex.storage(4L shl 30)<(3L shl 20))
    }

    @Test fun signedInspectionIsBehindTheExactFileSealAndClosesOnFailureOrRevocation() {
        val original = file()
        var calls = 0
        for (wrong in listOf(pin.copy(sha256 = p.digest("different")), pin.copy(bytes = pin.bytes + 1), original())) {
            val stream = original.inputStream()
            refused(if (wrong.type == "K01") "STALE" else "OUT_OF_SCOPE") {
                Session.openCharacter(stream, wrong, {}, {}) { calls++ }
            }
            assertFalse(stream.channel.isOpen)
        }
        assertEquals(0, calls)
        var revoked = false
        val delayed = original.inputStream()
        assertThrows(ControlDenied::class.java) {
            Session.openCharacter(delayed, pin, { if (revoked) throw ControlDenied("REVOKED") }, {}) {
                calls++
                revoked = true
            }
        }
        assertFalse(delayed.channel.isOpen)
        val rejected = original.inputStream()
        refused("UNREADABLE") {
            Session.openCharacter(rejected, pin, {}, {}) { calls++; throw Failure("UNREADABLE") }
        }
        assertFalse(rejected.channel.isOpen)
        Session.openCharacter(original.inputStream(), pin, {}, {}) { calls++ }.use {
            assertArrayEquals(bytes.copyOfRange(0, 98), it.read(0, 98))
        }
        assertEquals(3, calls)
    }

    @Test fun onlyExactFirstCharacterReceiptsAreOwnerPickerHints() {
        val changes = listOf<(JSONObject) -> Unit>(
            { it.put("profile", "K02") }, { it.put("profile", "E09") }, { it.put("incomplete", true) },
            { it.put("key", p.digest("wrong owner")) }, { it.put("published", true) },
            { it.put("qualityAccepted", true) }, { it.put("bytes", "1200") }, { it.put("bytes", 199) },
            { it.put("bytes", -1L) }, { it.put("sha256", "not a digest") },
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

    @Test fun localRevokeClosesAnIdleOriginalAndRetiresItsRangeReaderAtOnce() {
        val grants = NexusControlGrants(folder.newFolder()) { 100L }
        val principal = NexusControlGrants.OWNER
        val linked = original()
        val items = listOf(pin, linked).map { ControlItem(it.itemId, it.revision, it.sha256, it.bytes, it.type, it.json().toString()) }
        val token = grants.issueRead(principal, items, 60_000L)
        val stream = file().inputStream()
        grants.reserveRead(principal, token, linked.itemId, linked.revision).use { lease ->
            lease.attach(Session.open(stream, linked, {
                lease.requireOpen()
                assertEquals(lease.item, grants.requireRead(principal, token, linked.itemId, linked.revision))
            }, {}))
            assertArrayEquals(bytes.copyOfRange(5, 37), lease.reader().read(5, 32))
            grants.revokeId(grants.approvalId(token))
            assertFalse(stream.channel.isOpen)
            assertEquals("REVOKED", assertThrows(ControlDenied::class.java) { lease.reader() }.code)
        }
    }

    @Test fun ownerCanIdentifyEqualSizeScopesWithoutRenderingPrivatePinOrTrustMetadata() {
        fun summary(item: Pin): String {
            val row = ControlItem(item.itemId, item.revision, item.sha256, item.bytes, item.type, item.json().toString())
            return ControlApprovalDetails.summary(ControlApproval("a".repeat(64), NexusControlGrants.OWNER,
                60_000L, listOf(row), null))
        }
        val revision = pin.copy(revision = p.digest("different revision"))
        assertNotEquals(summary(pin), summary(revision))
        assertTrue(summary(pin).contains(pin.revision.take(12)))
        assertFalse(summary(pin).contains(pin.locator))
        assertFalse(summary(pin).contains(pin.anchor))
        val linked = original().copy(label = "file\u202E.png\u2028")
        val display = summary(linked)
        assertTrue(display.contains("file.png"))
        assertFalse(display.contains(linked.anchor))
        assertFalse(display.contains(linked.label))
        assertTrue(display.contains(linked.sha256.take(12)))
        assertNotEquals(summary(original(73)), summary(original(74)))
        val writer = ControlApproval("b".repeat(64), NexusControlGrants.OWNER,
            60_000L, emptyList(), ControlWrite("project_1", "public-trust-body", 1000))
        assertTrue(ControlApprovalDetails.summary(writer).contains("project_1"))
        assertFalse(ControlApprovalDetails.summary(writer).contains("public-trust-body"))
        assertTrue(ControlApprovalDetails.summary(writer.copy(consumed = true)).contains("Receipt only"))
    }
}
