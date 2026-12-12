package com.asterion.nexus

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import org.json.JSONObject

/**
 * Explicit host-only regression against Files InitialAcquisition and its
 * matching JNI library. No supplied files, keys, voice, or product data.
 * The fixture and signed spans are throwaway and do not qualify a model.
 */
object NexusCreatorAcousticsReplay {
    private val p = NexusCorpusProtocol
    private fun hash(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    @JvmStatic fun main(args: Array<String>) {
        val sound = args.contentEquals(arrayOf("--synthetic-jni-sound"))
        require(sound || args.contentEquals(arrayOf("--synthetic-jni")))
        val profile = if (sound) "E05" else "E06"
        val bridge = Class.forName("org.asterion.runtime.InitialAcquisition")
        fun method(name: String) = bridge.getMethod(name, ByteArray::class.java, ByteArray::class.java,
            ByteArray::class.java, ByteArray::class.java, PublicKey::class.java, File::class.java, java.lang.Long.TYPE)
        val advance = method("advanceStored")
        val verify = method("verifyStored")
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        fun sign(raw: ByteArray) = Signature.getInstance("SHA256withECDSA").run { initSign(key.private); update(raw); sign() }

        val id = UUID.randomUUID().toString()
        val wave = ByteBuffer.allocate(44 + 4096).order(ByteOrder.LITTLE_ENDIAN)
        wave.put("RIFF".toByteArray()).putInt(wave.capacity() - 8).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(4096)
        repeat(2048) { wave.putShort((16000 * StrictMath.sin(it * .25)).toInt().toShort()) }
        val creator = NexusCreatorCurriculum(id, profile, p.digest("test:acoustic"), 1)
        val sha = hash(wave.array())
        creator.add(sha) { count, emit ->
            if (sound) creator.sound(sha, wave.array(), count, {}, emit)
            else creator.voice(sha, wave.array(), count, {}, emit)
        }
        val temp = Files.createTempDirectory("creator-acoustics-replay").toFile().canonicalFile
        try {
            val root = File(temp,"nexus-creator-components/$id/spans")
            require(root.mkdirs())
            val pages = NexusCreatorSpans(root)
            val request = pages.stage(creator.request()) {}
            require(NexusCreatorOperator.eligible(request))
            val wire = p.utf8(p.canonical(request))
            val proof = sign(wire)
            var previous: ByteArray? = null
            var previousSignature: ByteArray? = null
            fun reopen() = verify.invoke(null, wire, proof, previous, previousSignature, key.public,
                root, NexusCreatorSpans.MAX_BYTES)
            val acoustic = if (sound) request.getJSONObject("proposal").getJSONObject("architecture")
                .getJSONObject("parameters").keys().asSequence().filter {
                    it.startsWith("parameter/structure.") || it.startsWith("parameter/score_context.")
                }.toSet().also { require(it.size == 19) }
            else setOf("parameter/alignment_features.0.weight", "parameter/alignment_features.0.bias",
                "parameter/transcription_context.weight", "parameter/transcription_context.bias")
            for (step in 4..16 step 4) {
                pages.recheck(request)
                val bytes = advance.invoke(null, wire, proof, previous, previousSignature,
                    key.public, root, NexusCreatorSpans.MAX_BYTES) as ByteArray
                val result = JSONObject(bytes.toString(Charsets.UTF_8))
                val summary = NexusCreatorTraining.checkProgress(request, result, hash(wire), hash(key.public.encoded),
                    previous?.let { hash(it) }, step)
                require(summary.getJSONObject("lastObservation").getBoolean("reportedOrdinalMatches"))
                val moved = result.getJSONArray("movedParameters")
                val active = (0 until moved.length()).map { moved.getString(it) }.toSet()
                require(active.containsAll(acoustic))
                previous = bytes
                previousSignature = sign(bytes)
                reopen()
                println("$profile step $step: " + summary.getInt("parameterCount") +
                    " scalar parameters; " + active.size + " tensors moved, including all " + acoustic.size + " head slots")
            }
            fun tamper(page: File) {
                require(page.canonicalFile == page && page.parentFile == root)
                val bytes = page.readBytes()
                page.writeBytes(bytes.clone().also { it[0] = (it[0].toInt() xor 1).toByte() })
                require(runCatching { reopen() }.isFailure)
                page.writeBytes(bytes)
                reopen()
            }
            val result = JSONObject(checkNotNull(previous).toString(Charsets.UTF_8))
            val tensor = result.getJSONObject("checkpoint").getJSONObject("parameters")
                .getJSONObject(if (sound) "parameter/score_context.weight" else "parameter/transcription_context.weight")
                .getJSONObject("tensor")
            val span = tensor.getJSONArray("nativeSpans").getJSONObject(0).getString("sha256")
            val sample = request.getJSONArray("samples").getJSONObject(0).getString("sampleSha256")
            require(p.sha.matches(span) && p.sha.matches(sample))
            tamper(File(root, "acquisition-span-$span"))
            tamper(File(root, "sample-$sample.json"))
            println("Changed acoustic tensor and source sample rejected; both verified after exact recovery")
        } finally { require(temp.deleteRecursively()) }
    }
}
