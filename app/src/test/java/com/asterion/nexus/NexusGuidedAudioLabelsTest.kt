package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** Anonymous generated windows and ephemeral keys only. These fixtures
 * supply no owner permission, performer, training result or competence. */
class NexusGuidedAudioLabelsTest {
    private val p = NexusCorpusProtocol
    private val labels = NexusGuidedAudioLabels
    private val owner = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val pin = NexusVoiceIntake.hash(owner.public.encoded)
    private val receipt = p.digest("anonymous fixture declaration, not actual permission")
    private val origin = "Anonymous generated host fixture"
    private val performer = "No person"
    private val maximum = NexusCreatorSpans.LEGACY_BYTES
    private fun wave(rate: Int, frames: Int, offset: Int): ByteArray = ByteBuffer.allocate(44 + frames * 4)
        .order(ByteOrder.LITTLE_ENDIAN).apply {
            put(p.utf8("RIFF")).putInt(capacity() - 8).put(p.utf8("WAVEfmt ")).putInt(16)
            putShort(1).putShort(2).putInt(rate).putInt(rate * 4).putShort(4).putShort(16)
            put(p.utf8("data")).putInt(capacity() - 44)
            repeat(frames) { i -> putShort(((i * (offset + 3) * 13) % 4096 - 2048).toShort()); putShort(((i * 11 + offset) % 2048 - 1024).toShort()) }
        }.array()
    private fun soundRows() = List(6) { i -> NexusGuidedAudioLabels.Original("fixture-sound:$i", wave(16000, 2048, i)) }
    private fun soundLabels() = List(6) { i -> NexusGuidedAudioLabels.Sound("Fixture request $i", "Observed generated form $i", "Fixture event", "1", "127") }
    private fun voiceRows() = List(2) { i -> NexusGuidedAudioLabels.Original("fixture-voice:$i", wave(8000, 1536, i + 19)) }
    private fun voice() = NexusGuidedAudioLabels.Voice("xx-fixture", "a", "a", "Generated fixture vowel", "Generated signal, no person",
        "4", "180", "8", "184", "A3", 0, 0.5, 0.5, 0.5, 0.3)
    private fun envelope(profile: String, selection: JSONObject): ByteArray {
        val raw = labels.compact(selection)
        val signature = Signature.getInstance("SHA256withECDSA").run { initSign(owner.private); update(p.utf8(raw)); sign() }
        return p.utf8(labels.compact(JSONObject().put("schema", if (profile == "E05") "nexus.initial-sound-approval/1" else "nexus.initial-voice-approval/2")
            .put("signed", raw).put("ownerSpkiHex", p.hex(owner.public.encoded)).put("signatureDerHex", p.hex(signature))))
    }
    private fun refuses(block: () -> Unit) {
        try { block(); fail("Expected refusal") } catch (_: IllegalArgumentException) { }
    }
    private fun asset(name: String) = listOf(File("src/main/assets", name), File("app/src/main/assets", name)).first(File::isFile).readBytes()

    @Test fun ordinarySoundNotesBecomeTheExistingSixRoleScopeWithoutInventedHoldouts() {
        val sources = soundRows()
        val q = labels.sound(sources, soundLabels(), origin, performer, receipt, pin, 1000, maximum)
        val permission = NexusSoundApproval.read(envelope("E05", q), pin, 1001)
        assertEquals(0, permission.heldOut.size)
        assertEquals(NexusGuidedAudioLabels.VALIDITY, permission.end - permission.start)
        val studies = permission.ordered(sources.reversed().map { NexusSoundApproval.Source(it.reference, it.wave) })
        assertEquals(sources.map { it.sha }, studies.map { it.waveSha256 })
        assertEquals(16, studies.last().event!!.onsetFrame)
        assertEquals(2032, studies.last().event!!.endFrameExclusive)
        val approved = NexusSoundIntake.inspect(studies, permission.boundaries, permission.heldOut, permission.scopeSha, maximum)
        val request = NexusSoundIntake.request(asset(NexusSoundIntake.ASSET), studies, permission.boundaries,
            permission.heldOut, approved, permission.scopeSha) { it == approved }
        NexusFullAcquisition.admit(request, checkNotNull(NexusFullAcquisition.route("E05")), approved.job, false, approved.binding)
        assertFalse(p.canonical(request).contains("fixture-sound:"))
    }
    @Test fun voiceSyllableCompilesAllNineRolesWithSourceMeasurementsAndSignedInitializer() {
        val sources = voiceRows()
        val q = labels.voice(sources, voice(), origin, performer, receipt, pin, 1000, maximum)
        val permission = NexusVoiceApproval.read(envelope("E06", q), pin, 1001)
        assertEquals(labels.voiceSeed, permission.initializationSeed)
        val input = sources.map { NexusVoiceIntake.Source(it.reference, it.wave) }
        val approved = NexusVoiceIntake.inspect(input, permission)
        val request = NexusVoiceIntake.request(asset(NexusVoiceIntake.ASSET), input, permission, approved)
        NexusFullAcquisition.admit(request, checkNotNull(NexusFullAcquisition.route("E06")), approved.job, false, approved.binding)
        assertEquals(labels.voiceSeed, request.getJSONObject("proposal").getJSONObject("acquisition").getLong("seed"))
        assertEquals(9, request.getJSONArray("samples").length())
        val flow = JSONObject(permission.observations.getValue("waveform-flow")).getJSONObject("observations")
        assertEquals(1536, flow.getJSONArray("source").length())
        assertNotEquals(flow.getJSONArray("source").toString(), flow.getJSONArray("state").toString())
        assertTrue(flow.getJSONArray("time").getDouble(0) > 0)
        val performance = JSONObject(permission.observations.getValue("performance")).getJSONObject("observations")
        assertEquals(1, performance.getJSONArray("phone_valid").getInt(0))
        assertEquals(0, performance.getJSONArray("phone_valid").getInt(1))
        assertEquals(-100, performance.getJSONArray("register").getInt(1))
        assertEquals(0, performance.getJSONArray("note_valid").getInt(0))
        assertTrue(performance.getJSONArray("acoustic").getDouble(0) > 0)
    }
    @Test fun missingObservationsBadClockDuplicateOriginalsAndExpiredApprovalsFailClosed() {
        val sound = soundRows()
        refuses { labels.sound(sound.dropLast(1) + sound.first().copy(reference = "another-pointer"), soundLabels(), origin, performer, receipt, pin, 1000, maximum) }
        refuses { labels.sound(sound, soundLabels().mapIndexed { i, row -> if (i == 5) row.copy(endMs = "129") else row }, origin, performer, receipt, pin, 1000, maximum) }
        refuses { labels.sound(sound, soundLabels().mapIndexed { i, row -> if (i == 1) row.copy(brief = "") else row }, origin, performer, receipt, pin, 1000, maximum) }
        val sources = voiceRows()
        refuses { labels.voice(sources, voice().copy(articulation = ""), origin, performer, receipt, pin, 1000, maximum) }
        refuses { labels.voice(sources, voice().copy(speechEndMs = "193"), origin, performer, receipt, pin, 1000, maximum) }
        refuses { labels.voice(sources, voice().copy(stress = Double.NaN), origin, performer, receipt, pin, 1000, maximum) }
        refuses { labels.voice(sources, voice().copy(words = "two syllables"), origin, performer, receipt, pin, 1000, maximum) }
        val raw = envelope("E06", labels.voice(sources, voice(), origin, performer, receipt, pin, 1000, maximum))
        refuses { NexusVoiceApproval.read(raw, pin, 1000 + labels.VALIDITY) }
        val changed = raw.toString(Charsets.UTF_8).replace("initializationSeed", "unreviewedSeed")
        refuses { NexusVoiceApproval.read(p.utf8(changed), pin, 1001) }
    }
}
