package com.asterion.nexus

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Only the application-side source adapter. No test contents are APK assets
 * or accepted native editions. The common receiver tests cover stream bytes,
 * publication, predecessor identity and independently signed observations. */
class NexusBundledExecutablesTest {
    private val p = NexusCorpusProtocol
    private val pack = p.digest("pack")
    private val raw = """{"packSha256":"$pack"}"""
    private val grant = p.digest(raw)
    private val pins = NexusExecutablePack.AssetPins(pack, grant)

    @Test fun noOptionForAbsentPartialOrInvalidRelease() {
        assertTrue(pins.available)
        for ((bytes, owner) in listOf("" to "", pack to "", "" to grant, pack to pack,
            pack.uppercase() to grant, pack to grant.dropLast(1))) {
            val invalid = NexusExecutablePack.AssetPins(bytes, owner)
            assertFalse(invalid.available)
            assertTrue(runCatching { invalid.verifiedText(raw.byteInputStream()) {} }.isFailure)
        }
    }

    @Test fun exactBoundedGrantBeforeDecodingAndSeparatePayloadPin() {
        assertEquals(raw, pins.verifiedText(raw.byteInputStream()) {})
        assertTrue(runCatching { pins.verifiedText((raw + " ").byteInputStream()) {} }.isFailure)
        assertTrue(runCatching { pins.verifiedText(raw.byteInputStream()) { error("cancelled") } }.isFailure)
        for (invalid in listOf(byteArrayOf(0xc0.toByte()), ByteArray(256 * 1024 + 1) { 97 })) {
            val matching = p.hex(MessageDigest.getInstance("SHA-256").digest(invalid))
            val approved = NexusExecutablePack.AssetPins(pack, matching)
            assertTrue(runCatching { approved.verifiedText(ByteArrayInputStream(invalid)) {} }.isFailure)
        }
        val owner = NexusExecutablePack.Grant(pack, p.digest("manifest"),
            NexusNativeTaskOptions.Admission(JSONObject(), JSONObject(), 1L), grant, raw, JSONObject())
        assertSame(owner, pins.admit(owner))
        assertTrue(runCatching { pins.admit(owner.copy(packSha256 = p.digest("other"))) }.isFailure)
        assertTrue(runCatching { pins.admit(owner.copy(grantSha256 = p.digest("other"))) }.isFailure)
    }
}
