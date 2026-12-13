package com.asterion.nexus

import org.json.JSONObject
import java.io.File
import java.lang.reflect.Modifier
import java.nio.ByteBuffer
import java.security.PublicKey

/**
 * No interpreter or model fallback in the phone host. Only the authenticated
 * native checkpoint reader can run this numerical component, under the exact
 * job lock. A continuation is inert private text, never an approved E09 plan.
 */
internal object NexusCreatorSequence {
    private val p = NexusCorpusProtocol
    private fun bridge() = Class.forName("org.asterion.runtime.InitialAcquisition", false, javaClass.classLoader)
        .getMethod("continueStored", ByteArray::class.java, ByteArray::class.java, ByteArray::class.java,
            ByteArray::class.java, PublicKey::class.java, File::class.java, java.lang.Long.TYPE, ByteArray::class.java)
        .also { require(Modifier.isStatic(it.modifiers) && it.returnType == ByteArray::class.java) }

    fun available(): Boolean = try {
        bridge()
        true
    } catch (_: ReflectiveOperationException) { false }
    catch (_: LinkageError) { false }
    catch (_: IllegalArgumentException) { false }
    catch (_: SecurityException) { false }

    private fun plain(value: String): Boolean = value.none {
        (it.isISOControl() && it !in "\r\n\t") || it.code == 0x061c || it.code in 0x200b..0x200f ||
            it.code in 0x202a..0x202e || it.code in 0x2066..0x2069 || it.code == 0xfeff
    } && Charsets.UTF_8.newEncoder().canEncode(value)

    fun valid(value: String): Boolean = value.length in 1..512 && value.isNotBlank() && plain(value) &&
        p.utf8(value).size <= 512

    fun eligible(request: JSONObject, profile: String): Boolean {
        if (profile !in setOf("E07", "E09") || request.getString("schema") != NexusCreatorSpans.SCHEMA ||
            request.getString("profile") != profile) return false
        val arch = request.getJSONObject("proposal").getJSONObject("architecture")
        val source = arch.getJSONObject("source")
        val name = if (profile == "E07") "writing.next-literal" else "creator.structure-continuation"
        val graph = arch.getJSONObject("programs").optJSONObject(name) ?: return false
        val owner = source.optJSONObject("ownedArchitecture") ?: return false
        val root = if (profile == "E07") "" else "program"
        return source.optString("task") == name && source.optString("sequenceRoot", "-") == root &&
            source.optString("contextEncoding") == "preceding-literal-bytes-msb-bipolar/1" &&
            graph.optString("entry") == "sequence" && owner.optString("profile") == profile &&
            graph.optString("owned_architecture") == p.digest(owner)
    }

    fun invoke(request: ByteArray, requestProof: ByteArray, committed: ByteArray, proof: ByteArray,
               key: PublicKey, spans: File, prompt: String): ByteArray {
        require(valid(prompt))
        val maximum=NexusCreatorSpans.maximum(NexusJournalWire.decode(request,NexusJournalWire.request))
        return bridge().invoke(null, request, requestProof, committed, proof,
            key, spans, maximum, p.utf8(prompt)) as ByteArray
    }

    fun check(bytes: ByteArray, id: String, profile: String, binding: String, digest: String,
              requestSha: String, prompt: String): JSONObject {
        require(bytes.size in 1..4096 && valid(prompt) && p.uuid.matches(id) &&
            profile in setOf("E07", "E09") && listOf(binding, digest, requestSha).all { p.sha.matches(it) })
        val result = JSONObject(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString())
        require(result.getString("schema") == "asterion.initial-native-continuation/1" &&
            result.getString("job") == id && result.getString("profile") == profile &&
            result.getString("approvalBinding") == binding && result.getString("digest") == digest &&
            result.getString("requestSha256") == requestSha && result.getString("promptSha256") == p.digest(prompt))
        val steps = NexusCreatorCurriculum.STEPS.toLong()
        p.integer(result, "step", steps, steps)
        for (field in listOf("qualityVerified","accepted","canonicalWrite","packageCreated","acquisitionPerformed"))
            require(result.get(field) == false)
        val text = result.get("generated")
        require(text is String && plain(text) && p.utf8(text).size == p.integer(result,"byteCount",1,64).toInt())
        val probability = result.get("topProbability")
        require(probability is Number && probability.toDouble() in 0.0..1.0)
        return result
    }
}
