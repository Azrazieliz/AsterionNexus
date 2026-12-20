package com.asterion.nexus

import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** Anonymous test keys and generated windows only. No signing entry in the app. */
class NexusSoundApprovalTest {
    private val p = NexusCorpusProtocol
    private val fixture = NexusSoundIntakeTest().inputs
    private val sources = fixture.map { NexusSoundApproval.Source(it.reference, it.wave) }
    private val owner = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val pin = p.hex(MessageDigest.getInstance("SHA-256").digest(owner.public.encoded))
    private fun provenance(i: Int) = JSONObject().put("source", p.digest("source:$i"))
        .put("identity", p.digest("identity:$i")).put("work", p.digest("work:$i"))
        .put("sha256", p.digest("sha:$i")).put("lineage", JSONArray(listOf(p.digest("lineage:$i"))))
        .put("rightsReceipt", p.digest("rights:$i"))

    private fun compact(row: JSONObject) = Json.parseToJsonElement(row.toString()).toString()
    private fun sheet(change: (JSONObject) -> Unit = {}): ByteArray {
        val records = JSONArray()
        for ((i, row) in fixture.withIndex()) {
            val item = provenance(i).put("role", row.role.title).put("sha256", row.waveSha256)
                .put("rightsReceipt", row.rightsReceiptSha256)
            row.guide?.let { item.put("brief", it.brief).put("scoreOrForm", it.scoreOrForm) }
            row.event?.let { item.put("nativeConstruction", JSONObject().put("name",it.name)
                .put("onsetFrame",it.onsetFrame).put("endFrameExclusive",it.endFrameExclusive)) }
            records.put(item)
        }
        val selection = JSONObject().put("schema","nexus.initial-sound-selection/1").put("profile","E05")
            .put("ownerSpkiPin",pin).put("template",NexusSoundIntake.TEMPLATE)
            .put("scope","unsealed-private-construction-and-study-retention")
            .put("selection",records).put("heldOut",JSONArray().put(provenance(9)))
            .put("boundaries","Generated fixture only").put("notBeforeUtcMs",1000).put("expiresAtUtcMs",2000)
            .put("steps",16).put("checkpoint",4).put("maximumStorageBytes",NexusCreatorSpans.MAX_BYTES)
        change(selection)
        val raw = compact(selection)
        val der = Signature.getInstance("SHA256withECDSA").run {
            initSign(owner.private); update(p.utf8(raw)); sign()
        }
        return p.utf8(compact(JSONObject().put("schema","nexus.initial-sound-approval/1")
            .put("signed",raw).put("ownerSpkiHex",p.hex(owner.public.encoded)).put("signatureDerHex",p.hex(der))))
    }
    private fun rejected(block: () -> Unit) {
        try { block(); fail("Expected the Sound approval to be refused") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun inspectionShowsOnlyAuthenticatedStudyHashesAndDoesNotRebindAfterReplacement() {
        val raw = sheet()
        val preview = NexusAudioStudySheet.inspect("E05", raw, pin, 1000)
        assertEquals(fixture.map { it.role.title to it.waveSha256 }, preview.recordings)
        assertEquals(p.hex(MessageDigest.getInstance("SHA-256").digest(raw)), preview.sheetSha)
        assertEquals("Generated fixture only", preview.boundaries)
        val sha = fixture.first().waveSha256
        assertTrue(preview.excerptLabel(NexusAudioExcerpt.Kind.SOUND, sha, 1999).contains("Exact WAV match"))
        assertFalse(preview.excerptLabel(NexusAudioExcerpt.Kind.SOUND, sha, 2000).contains("Exact WAV match"))
        assertFalse(preview.excerptLabel(NexusAudioExcerpt.Kind.SINGING, sha, 1999).contains("Exact WAV match"))
        assertFalse(preview.excerptLabel(NexusAudioExcerpt.Kind.SOUND, p.digest("sha:9"), 1999).contains("Exact WAV match"))
        rejected { NexusAudioStudySheet.inspect("E05", raw, p.digest("another"), 1000) }
        rejected { NexusAudioStudySheet.inspect("E05", raw, pin, 2000) }
        rejected { NexusAudioStudySheet.inspect("E05", sheet { it.put("boundaries","false\u202eorder") }, pin, 1000) }
        val replacement = NexusAudioStudySheet.inspect("E05",
            sheet { it.put("boundaries","Changed approval") }, pin, 1000)
        NexusAudioStudySheet.recheck(preview.sheetSha, preview.sheetSha)
        rejected { NexusAudioStudySheet.recheck(preview.sheetSha, replacement.sheetSha) }
    }

    @Test fun sameValidSignedSoundScopeDoesNotSubstituteADifferentSheetEnvelope() {
        val raw=sheet()
        val envelope=kotlinx.serialization.json.Json.parseToJsonElement(String(raw,Charsets.UTF_8))
            as kotlinx.serialization.json.JsonObject
        val reordered=kotlinx.serialization.json.JsonObject(envelope.entries.reversed().associate{it.key to it.value})
        val original=NexusSoundApproval.read(raw,pin,1500)
        val alternate=NexusSoundApproval.read(p.utf8(reordered.toString()),pin,1500)
        assertEquals(original.scopeSha,alternate.scopeSha)
        assertNotEquals(original.sheetSha,alternate.sheetSha)
        val admitted=NexusSoundIntake.inspect(original.ordered(sources),original.boundaries,original.heldOut,
            original.scopeSha,original.maximumStorageBytes)
        val files=(0..6).map{"content://com.android.externalstorage.documents/document/primary%3Asound-"+it}
        val saved=NexusAudioStudySelection.Saved("E05",admitted.job,admitted.binding,original.maximumStorageBytes,
            pin,original.sheetSha,original.scopeSha,files)
        saved.requireSheet(original.sheetSha,original.scopeSha)
        rejected{saved.requireSheet(alternate.sheetSha,alternate.scopeSha)}
        rejected{NexusSoundApproval.read(raw,pin,2000)}
    }

    @Test fun exactSignatureAndRoleHashesBindIndependentOfPickerOrder() {
        val permission = NexusSoundApproval.read(sheet(),pin,1000)
        val roles = permission.ordered(sources.reversed())
        assertEquals(fixture,roles)
        val selection = NexusSoundIntake.inspect(roles,permission.boundaries,permission.heldOut,permission.scopeSha)
        assertNotEquals(selection, NexusSoundIntake.inspect(roles,permission.boundaries,permission.heldOut,p.digest("other")))
        rejected { permission.ordered(sources.drop(1)) }
        rejected { permission.ordered(sources.drop(1) + sources.last()) }
        rejected { permission.ordered(sources.drop(1) + sources.first().copy(bytes = ByteArray(8236))) }
    }

    @Test fun refuseWrongOrExpiredOwnerTamperedLabelsAndIndependentlySignedOverreach() {
        val raw = sheet()
        rejected { NexusSoundApproval.read(raw,p.digest("untrusted"),1500) }
        rejected { NexusSoundApproval.read(raw,pin,999) }
        rejected { NexusSoundApproval.read(raw,pin,2000) }
        val tampered = raw.toString(Charsets.UTF_8).replace("Generated fixture", "Edited fixture")
        rejected { NexusSoundApproval.read(p.utf8(tampered),pin,1500) }
        val authorizedStorage=512L shl 20
        assertEquals(authorizedStorage,NexusSoundApproval.read(sheet{it.put("maximumStorageBytes",authorizedStorage)},
            pin,1500).maximumStorageBytes)
        for(outside in listOf(NexusCreatorSpans.STORAGE_LIMIT+1,NexusCreatorSpans.MIN_BYTES-1))
            assertThrows(NexusCorpusProtocol.Denied::class.java){
                NexusSoundApproval.read(sheet{it.put("maximumStorageBytes",outside)},pin,1500)
            }
        for ((key, value) in listOf("scope" to "issuance", "profile" to "E06", "steps" to 15,
            "model" to "import", "template" to p.digest("foreign"))) {
            rejected { NexusSoundApproval.read(sheet { it.put(key,value) },pin,1500) }
        }
        for (field in listOf("source","identity","work","lineage","sha256")) {
            rejected {
                NexusSoundApproval.read(sheet {
                    val fit = it.getJSONArray("selection").getJSONObject(0)
                    it.getJSONArray("heldOut").getJSONObject(0).put(field,fit.get(field))
                },pin,1500)
            }
        }
        rejected { NexusSoundApproval.read(sheet {
            it.getJSONArray("heldOut").getJSONObject(0).put("lineage",JSONArray(listOf(fixture[4].waveSha256)))
        },pin,1500) }
        rejected { NexusSoundApproval.read(sheet {
            it.getJSONArray("selection").getJSONObject(2).put("brief","injected")
        },pin,1500) }
    }
}
