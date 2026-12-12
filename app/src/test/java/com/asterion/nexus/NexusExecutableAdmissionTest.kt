package com.asterion.nexus

import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Only admission logic. The ephemeral host witness here is NOT a native
 * original, a measured K06 observation or an acceptance claim. */
class NexusExecutableAdmissionTest {
    private val p = NexusCorpusProtocol
    private val importer = NexusExecutablePack
    private val roster = NexusFirstPlan.profiles.mapIndexed { i, role ->
        JSONObject().put("namespace", "de305d54-75b4-431b-adb2-" + (i+1).toString(16).padStart(12, '0'))
            .put("profile", role).put("revision", "1".repeat(64)).put("manifestChunk", "2".repeat(64))
            .put("closureDigest", "3".repeat(64)).put("candidateSha256", p.digest(role))
    }
    private fun binding(role: String) = JSONObject()
        .put("previous", roster[roster.indexOfFirst { it.get("profile") == role } - 1])
        .put("planSha256", p.digest("plan")).put("operatorSpkiPin", p.digest("operator"))
        .put("checkerPin", JSONObject.NULL).put("seedObservationSha256", JSONObject.NULL)
    @Test fun previousMustMatchTheWholeExactPin() {
        for (role in NexusExecutableStream.roles.dropLast(1)) {
            val b = binding(role)
            importer.checkBinding(role, b, roster, JSONObject())
            val wrong = p.copy(b.getJSONObject("previous")).put("manifestChunk", p.digest("changed"))
            assertTrue(runCatching { importer.checkBinding(role, b.put("previous", wrong), roster, JSONObject()) }.isFailure)
        }
    }

    @Test fun creatorRequiresIndependentExactSignedMotionWitness() {
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val equations = listOf("D23/seed_tip_endpoint_metres","D23/seed_tip_endpoint_velocity_metres_per_second")
        val allocation = JSONObject()
        val readings = JSONObject()
        for (name in equations + listOf("analytic_mechanisms","honest_entry_status")) {
            val identity = if (name in equations) name else "G11/D23/K06/" + name
            val base = JSONObject().put("owner", "checker").put("revision", p.digest(name))
            allocation.put(name, p.copy(base).put("identity", identity).put("kind", "exact"))
            readings.put(name, p.copy(base).put("inputDigest", p.digest(identity)).put("receipt", "fixture"))
        }
        val controls = JSONObject().put("requestDigest", p.digest("request")).put("truthDigest", p.digest("truth"))
        val frozen = p.copy(controls).put("identity", "task").put("profile", "K06").put("gate","G11")
            .put("fixtures", JSONArray().put("D23")).put("workedEquations", JSONArray(equations)).put("instruments", allocation)
        val observation = p.copy(controls).put("task", "task").put("observedSeedDigest", p.digest("seed"))
            .put("instruments", readings)
        val signed = JSONObject().put("schema", "nexus.pre-creator-observation/1")
            .put("creatorNamespace", roster.last().get("namespace")).put("seed", roster[5])
            .put("seedObservation", observation).toString()
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private); update(p.utf8(signed)); sign()
        }
        val checker = JSONObject().put("signed", signed).put("signatureDerHex", p.hex(signature))
            .put("checkerSpkiHex", p.hex(key.public.encoded)).put("frozen", frozen)
        val binding = binding("E09").put("checkerPin", p.digest(checker)).put("seedObservationSha256", p.digest(signed))
        importer.checkBinding("E09", binding, roster, checker)
        val forgedRoster = roster.toMutableList().apply { set(5, p.copy(get(5)).put("closureDigest", p.digest("substitute"))) }
        assertTrue(runCatching { importer.checkBinding("E09", binding, forgedRoster, checker) }.isFailure)
        val self = p.hex(MessageDigest.getInstance("SHA-256").digest(key.public.encoded))
        assertTrue(runCatching {
            importer.checkBinding("E09", p.copy(binding).put("operatorSpkiPin", self), roster, checker)
        }.isFailure)
        val altered = p.copy(checker).put("signed", signed+" ")
        val repinned = p.copy(binding).put("checkerPin", p.digest(altered)).put("seedObservationSha256", p.digest(signed+" "))
        assertTrue(runCatching { importer.checkBinding("E09", repinned, roster, altered) }.isFailure)
    }
}
