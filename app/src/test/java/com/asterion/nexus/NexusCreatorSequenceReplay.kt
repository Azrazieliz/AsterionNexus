package com.asterion.nexus

import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import kotlin.math.*
import org.json.JSONObject

/**
 * Explicit host-only numerical regression. Never linked into the app. No
 * prompt, user directory, teaching documents or key material are accepted.
 * Requires the already-built Files V2 Java class + matching Linux JNI on the
 * test classpath and java.library.path. There is deliberately no substitute
 * native producer. This checks acquired numerical contents, not qualification.
 */
object NexusCreatorSequenceReplay {
    private val p = NexusCorpusProtocol
    private fun hash(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun read(file: File, length: Int): ByteArray {
        require(length in 1..131072 && file.canonicalFile == file &&
            Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.length() == length.toLong())
        return ByteArray(length).also { bytes ->
            DataInputStream(file.inputStream()).use { it.readFully(bytes); require(it.read() == -1) }
        }
    }

    private fun values(root: File, record: JSONObject, elements: Int, width: Int): DoubleArray {
        require(elements in 1..3168 && width in listOf(4,8))
        val data = ByteArray(elements * width)
        require(record.getInt("bytes") == data.size && record.getString("dtype") == if (width == 4) "f32le" else "f64le")
        val spans = record.getJSONArray("nativeSpans")
        var cursor = 0
        repeat(spans.length()) {
            val part = spans.getJSONObject(it)
            val sha = part.getString("sha256")
            val size = part.getInt("bytes")
            require(p.sha.matches(sha) && size in 1..(data.size - cursor) && size % width == 0)
            val bytes = read(File(root, "acquisition-span-" + sha), size)
            require(hash(bytes) == sha)
            bytes.copyInto(data, cursor)
            cursor += size
        }
        require(cursor == data.size && hash(data) == record.getString("sha256"))
        val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        return DoubleArray(elements) {
            (if (width == 4) buffer.float.toDouble() else buffer.double).also { require(it.isFinite()) }
        }
    }

    private data class Revision(val before: Map<String, FloatArray>, val after: Map<String, FloatArray>)

    // Native last.loss observes the forward pass immediately BEFORE the final
    // update. Undo only that AdamW update using both authentic f64 moments.
    // The retained tensor was rounded to f32; compare within an explicit
    // tolerance rather than claiming its predecessor is bitwise reversible.
    private fun reopen(request: JSONObject, progress: JSONObject, root: File): Revision {
        val proposal = request.getJSONObject("proposal")
        val plan = proposal.getJSONObject("acquisition")
        val arch = proposal.getJSONObject("architecture")
        val entry = arch.getJSONObject("source").getString("task")
        val graph = arch.getJSONObject("programs").getJSONObject(entry)
        val profile = request.getString("profile")
        val expected = when (profile) {
            "E07" -> "0a7512e9ae93a830f529f9ad23be5ecbb4ae16596d5cce36d25354a1a87704aa"
            "E09" -> "ea8014050cbcf557c68b9c4c93dfcd4792004d9ee2811bc0effd66b0fa44c280"
            else -> error("Expected the admitted sequence owner")
        }
        require(p.digest(graph) == expected)
        val prefix = if (profile == "E07") "parameter/" else "parameter/program."
        val rate = plan.getDouble("learning_rate")
        val decay = plan.getDouble("weight_decay")
        val descriptors = graph.getJSONObject("parameters")
        val checkpoint = progress.getJSONObject("checkpoint")
        val rows = checkpoint.getJSONObject("parameters")
        val step = checkpoint.getInt("step")
        val firstCorrection = 1.0 - .9.pow(step)
        val secondCorrection = 1.0 - .999.pow(step)
        val before = mutableMapOf<String, FloatArray>()
        val after = mutableMapOf<String, FloatArray>()
        require(rows.length() == 17 && descriptors.length() == rows.length())
        for (name in descriptors.keys()) {
            require(name.startsWith(prefix) && name.endsWith(".weight"))
            val key = name.removePrefix(prefix).removeSuffix(".weight")
            val shape = descriptors.getJSONObject(name).getJSONArray("shape")
            val n = (0 until shape.length()).fold(1) { count, i -> count * shape.getInt(i) }
            val row = rows.getJSONObject(name)
            require(row.getInt("step") == step &&
                row.getJSONObject("tensor").getString("sha256") == progress.getJSONObject("tensorSha256").getString(name))
            for (slot in listOf("tensor","first","second"))
                require(shape.toString() == row.getJSONObject(slot).getJSONArray("shape").toString())
            val actual = values(root, row.getJSONObject("tensor"), n, 4)
            val first = values(root, row.getJSONObject("first"), n, 8)
            val second = values(root, row.getJSONObject("second"), n, 8)
            after[key] = FloatArray(n) { actual[it].toFloat() }
            before[key] = FloatArray(n) {
                require(second[it] >= 0.0)
                val move = rate * (first[it] / firstCorrection) / (sqrt(second[it] / secondCorrection) + 1e-8)
                ((actual[it] + move) / (1 - rate * decay)).toFloat().also { value -> require(value.isFinite()) }
            }
        }
        require(before.values.sumOf { it.size } == 9744)
        return Revision(before, after)
    }

    // Independent typed equations, not an interpreter for supplied graphs.
    // Project previous bytes to native memory separately from causal tokens.
    private fun logits(w: Map<String, FloatArray>, input: IntArray, memory: FloatArray): Array<FloatArray> {
        require(input.size == 24 && memory.size == 32 && input.all { it in 8..263 })
        fun linear(name: String, x: FloatArray): FloatArray {
            val weights = w.getValue(name)
            return FloatArray(weights.size / x.size) { out ->
                x.indices.sumOf { i -> x[i].toDouble() * weights[out*x.size+i] }.toFloat()
            }
        }
        fun norm(name: String, x: FloatArray): FloatArray {
            val divisor = sqrt(x.sumOf { it.toDouble() * it } / x.size + 1e-6)
            val scale = w.getValue(name)
            return FloatArray(x.size) { (x[it] / divisor * scale[it]).toFloat() }
        }
        fun FloatArray.plusRow(other: FloatArray) = FloatArray(size) { this[it] + other[it] }
        fun attend(base: String, x: Array<FloatArray>, keys: Array<FloatArray>, causal: Boolean): Array<FloatArray> {
            val k = keys.map { linear(base + ".k", it) }
            val v = keys.map { linear(base + ".v", it) }
            return Array(x.size) { row ->
                val q = linear(base + ".q", x[row])
                val mixed = FloatArray(12)
                for (offset in listOf(0,6)) {
                    val channels = offset until offset + 6
                    val scores = DoubleArray(if (causal) row + 1 else keys.size) { j ->
                        channels.sumOf { q[it].toDouble() * k[j][it] } / sqrt(6.0)
                    }
                    val max = scores.max()
                    val exps = scores.map { exp(it - max) }
                    val sum = exps.sum()
                    for (ch in channels) mixed[ch] = exps.indices.sumOf { exps[it] / sum * v[it][ch] }.toFloat()
                }
                linear(base + ".out", mixed)
            }
        }
        val table = w.getValue("tokens")
        val embedded = Array(24) { row ->
            FloatArray(12) { ch ->
                val phase = row * 10000.0.pow(-2.0 * (ch / 2) / 12)
                val position = if (ch % 2 == 0) sin(phase) else cos(phase)
                table[input[row]*12 + ch] + position.toFloat()
            }
        }
        val self = Array(24) { norm("blocks.0.norms.0", embedded[it]) }
        val reading = attend("blocks.0.self_attention", self, self, true)
        val next = Array(24) { embedded[it].plusRow(reading[it]) }
        val query = Array(24) { norm("blocks.0.norms.1", next[it]) }
        val prior = Array(4) { memory.copyOfRange(8*it,8*it+8) }
        val context = attend("blocks.0.native_attention", query, prior, false)
        return Array(24) { row ->
            val residual = next[row].plusRow(context[row])
            val scaled = norm("blocks.0.norms.2", residual)
            val up = linear("blocks.0.ff.up", scaled)
            val gate = linear("blocks.0.ff.gate", scaled)
            val product = FloatArray(up.size) { i ->
                val z = gate[i].toDouble()
                up[i] * (z / (1.0 + exp(-z))).toFloat()
            }
            val out = residual.plusRow(linear("blocks.0.ff.down", product))
            linear("logits", norm("norm", out)).also { require(it.size == 264 && it.all(Float::isFinite)) }
        }
    }

    private fun crossEntropy(scores: Array<FloatArray>, labels: IntArray): Double = scores.indices.sumOf { i ->
        val max = scores[i].max().toDouble()
        ln(scores[i].sumOf { exp(it - max) }) + max - scores[i][labels[i]]
    } / scores.size

    // Bounded printable-literal trajectory on an independent synthetic prefix.
    // Not E07 output for an owner, an E09 program, or a quality assertion.
    private fun trajectory(parameters: Map<String, FloatArray>, prefix: ByteArray, count: Int): ByteArray {
        require(prefix.size >= 28 && count in 1..32)
        var history = prefix
        val out = ByteArray(count)
        repeat(count) { i ->
            val start = history.size - 28
            val tokens = IntArray(24) { (history[start + 4 + it].toInt() and 255) + 8 }
            val memory = FloatArray(32) {
                if ((history[start + it / 8].toInt() shr (7 - it%8)) and 1 == 1) 1f else -1f
            }
            val scores = logits(parameters, tokens, memory).last()
            out[i] = (32..126).maxBy { scores[it + 8] }.toByte()
            history += out[i]
        }
        return out
    }

    private fun replay(request: JSONObject, result: JSONObject, root: File): Pair<Double, Double> {
        val revision = reopen(request, result, root)
        val last = result.getJSONObject("last")
        // Independent of the native last.sample display field. This exact
        // host fixture has one stage, one pass, no skipped or repeated rows.
        val expected = last.getInt("step") - 1
        val observed = NexusCreatorTraining.observation(request, result, expected + 1)
        require(observed.getInt("ordinal") == expected)
        val index = request.getJSONArray("samples").getJSONObject(expected)
        require(index.getString("sampleSha256") == observed.getString("sampleSha256"))
        if (!observed.getBoolean("reportedOrdinalMatches")) {
            println("Untrusted native sample field: " + last.opt("sample") + "; independently selected " + expected)
        }
        val digest = index.getString("sampleSha256")
        require(p.sha.matches(digest))
        val bytes = read(File(root,"sample-" + digest + ".json"), index.getInt("sampleBytes"))
        require(hash(bytes) == digest)
        val sample = JSONObject(bytes.toString(Charsets.UTF_8))
        require(sample.getString("stage") == last.getString("stage") &&
            sample.getJSONArray("evidence").toString() == last.getJSONArray("evidence").toString())
        fun data(name: String) = sample.getJSONObject("fields").getJSONObject(name).getJSONArray("values")
        val tokens = IntArray(24) { data("input").getInt(it) }
        val memory = FloatArray(32) { data("native").getInt(it).toFloat() }
        val labels = IntArray(24) { data("target").getInt(it) }
        require((0..22).all { labels[it] == tokens[it + 1] } && memory.all { abs(it) == 1f })
        val before = logits(revision.before, tokens, memory)
        val actual = logits(revision.after, tokens, memory)
        val alternate = tokens.copyOf().apply { this[23] = if (this[23] == 8) 9 else 8 }
        val changed = logits(revision.after, alternate, memory)
        require((0..22).all { actual[it].contentEquals(changed[it]) } && !actual.last().contentEquals(changed.last()))
        val opposite = logits(revision.after, tokens, FloatArray(32) { -memory[it] })
        require(!actual.last().contentEquals(opposite.last()))
        val reference = last.getDouble("loss")
        val error = abs(reference - crossEntropy(before, labels))
        val shift = abs(crossEntropy(actual, labels) - reference)
        require(error <= 2e-6 && shift > 10 * error) { "Loss replay drift: " + error + "; post-update gap: " + shift }
        if (result.getBoolean("complete")) {
            val prefix = "A separate neutral sample for the numerical continuity check.".toByteArray()
            val full = trajectory(revision.after, prefix, 16)
            val bytes8 = trajectory(revision.after, prefix, 8)
            val reopened = reopen(request, result, root)
            val suffix = trajectory(reopened.after, (prefix + bytes8).takeLast(28).toByteArray(), 8)
            require(full.contentEquals(bytes8 + suffix))
            println(result.getString("profile") + " synthetic 8+8=16 continuation sha256=" + hash(full))
        }
        return error to shift
    }

    // Independent JDK UTF-8 decoder rather than the native byte state machine.
    // Test every produced byte, including incomplete UTF-8 lead/trail units,
    // against logits from the reopened parameter tensors.
    private fun nativeReplay(root: File, request: JSONObject, result: JSONObject,
                             run: (String) -> JSONObject) {
        val w = reopen(request, result, root).after
        val prefix = "A separate neutral sample for the numerical continuity check."
        val receipt = run(prefix)
        val output = receipt.getString("generated").toByteArray()
        require(output.size == 64)
        val start = prefix.toByteArray()
        val decoder = Charsets.UTF_8.newDecoder()
        val chars = java.nio.CharBuffer.allocate(65)
        val candidate = ByteArray(64)
        fun allowed(n: Int, byte: Int): Boolean {
            candidate[n] = byte.toByte()
            val source = ByteBuffer.wrap(candidate, 0, n + 1)
            chars.clear()
            decoder.reset()
            if (decoder.decode(source, chars, false).isError) return false
            if (source.hasRemaining()) {
                val lead = candidate[source.position()].toInt() and 255
                val size = if (lead < 224) 2 else if (lead < 240) 3 else 4
                return source.position() + size <= 64
            }
            chars.flip()
            return NexusCreatorSequence.valid("_" + chars)
        }
        for (i in output.indices) {
            val history = start + output.copyOf(i)
            val index = history.size - 28
            val tokens = IntArray(24) { (history[index + 4 + it].toInt() and 255) + 8 }
            val memory = FloatArray(32) {
                if ((history[index + it / 8].toInt() shr (7 - it%8)) and 1 == 1) 1f else -1f
            }
            val scores = logits(w,tokens,memory).last()
            val actual = output[i].toInt() and 255
            val chosen = (0..255).filter { allowed(i, it) }.maxBy { scores[it+8] }
            require(chosen == actual) { "Independent decoder differs from native at byte " + i }
            candidate[i] = actual.toByte()
            if (i == 0) {
                val maximum = scores.max().toDouble()
                val probability = exp(scores[actual + 8] - maximum) / scores.sumOf { exp(it - maximum) }
                require(abs(probability - receipt.getDouble("topProbability")) < 1e-8)
            }
        }
        val text = receipt.getString("generated")
        val split = text.offsetByCodePoints(0, text.codePointCount(0, text.length) / 2)
        val repeated = run(prefix + text.substring(0, split)).getString("generated")
        val suffix = text.substring(split).toByteArray()
        // Last three bytes of an independent run can be constrained by the
        // UTF-8 end boundary of its own 64-byte envelope.
        val n = suffix.size - 3
        require(n > 0 && suffix.copyOf(n).contentEquals(repeated.toByteArray().copyOf(n)))
        require(run(prefix).getString("generated") == text)
        run("語")
        run("é".repeat(256))
        println(result.getString("profile") + " native sequence: all 64 next-byte choices, softmax, exact replay and " +
            n + " resumed bytes matched; sha256=" + hash(output))
    }

    @JvmStatic fun main(args: Array<String>) {
        val inference = args.contentEquals(arrayOf("--synthetic-inference"))
        require(inference || args.contentEquals(arrayOf("--synthetic-jni"))) { "Only the isolated native numerical regression is supported" }
        val bridge = Class.forName("org.asterion.runtime.InitialAcquisition")
        fun method(name: String) = bridge.getMethod(name, ByteArray::class.java, ByteArray::class.java,
            ByteArray::class.java, ByteArray::class.java, PublicKey::class.java, File::class.java, java.lang.Long.TYPE)
        val advance = method("advanceStored")
        val verify = method("verifyStored")
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        fun sign(raw: ByteArray) = Signature.getInstance("SHA256withECDSA").run { initSign(key.private); update(raw); sign() }
        for (profile in listOf("E07","E09")) {
            val id = UUID.randomUUID().toString()
            val evidence = if (profile == "E07") "Morning light passed through the leaves above a quiet street. ".repeat(3)
                else """{"surface":{"width":128,"height":64},"operation":"measure","decision":"review"}"""
            val author = NexusCreatorCurriculum(id, profile, p.digest("synthetic replay " + profile), 1)
            author.add(p.digest(evidence)) { n, emit -> NexusCreatorExamples.text(p.utf8(evidence), profile == "E09", n, emit) }
            val temp = Files.createTempDirectory("creator-sequence-replay").toFile().canonicalFile
            try {
                val root = File(temp,"nexus-creator-components/" + id + "/spans")
                require(root.mkdirs())
                val pages = NexusCreatorSpans(root)
                val request = pages.stage(author.request()) {}
                val wire = p.utf8(p.canonical(request))
                val proof = sign(wire)
                var previous: ByteArray? = null
                var previousSignature: ByteArray? = null
                var worst = 0.0
                var smallestChange = Double.POSITIVE_INFINITY
                for (step in 4..16 step 4) {
                    pages.recheck(request)
                    val progress = advance.invoke(null, wire, proof, previous, previousSignature,
                        key.public, root, NexusCreatorSpans.MAX_BYTES) as ByteArray
                    val receipt = JSONObject(progress.toString(Charsets.UTF_8))
                    NexusCreatorTraining.checkProgress(request, receipt, hash(wire), hash(key.public.encoded),
                        previous?.let { hash(it) }, step)
                    val signature = sign(progress)
                    verify.invoke(null, wire, proof, progress, signature, key.public, root, NexusCreatorSpans.MAX_BYTES)
                    if (inference) {
                        require(receipt.getJSONObject("last").getInt("sample") == step - 1)
                        if (step < 16) {
                            val declined = runCatching { NexusCreatorSequence.invoke(wire,proof,progress,signature,
                                key.public,root,"Incomplete checkpoint") }.exceptionOrNull()
                            require(declined?.cause is java.io.IOException)
                        }
                    }
                    val (error, change) = replay(request, receipt, root)
                    worst = max(worst, error)
                    smallestChange = min(smallestChange, change)
                    previous = progress
                    previousSignature = signature
                }
                val final = JSONObject(checkNotNull(previous).toString(Charsets.UTF_8))
                fun snapshot() = checkNotNull(root.listFiles()).associate { it.name to hash(it.readBytes()) }
                fun invoke(raw: ByteArray, signature: ByteArray, prompt: String): ByteArray =
                    NexusCreatorSequence.invoke(wire, proof, raw, signature, key.public, root, prompt)
                fun reject(raw: ByteArray, signature: ByteArray) {
                    val error = runCatching { invoke(raw, signature, "Plain test query") }.exceptionOrNull()
                    require(error?.cause is java.io.IOException) { "Expected native query refusal" }
                }
                if (inference) {
                    val baseline = snapshot()
                    val prior = checkNotNull(previous)
                    val signature = checkNotNull(previousSignature)
                    val binding = request.getJSONObject("proposal").getJSONObject("architecture")
                        .getJSONObject("source").getString("approvalBinding")
                    require(NexusCreatorSequence.eligible(request, profile))
                    require(NexusCreatorTraining.continuationAvailable())
                    nativeReplay(root, request, final) { prompt ->
                        NexusCreatorSequence.check(invoke(prior,signature,prompt),
                            id,profile,binding,hash(prior),hash(wire),prompt)
                    }
                    val stale = p.copy(final)
                    stale.getJSONObject("last").put("sample",26)
                    val wrong = p.utf8(p.canonical(stale))
                    reject(wrong,sign(wrong))
                    reject(prior,sign(wire))
                    require(snapshot() == baseline) { "Read-only query changed a retained journal byte" }
                }
                val rows = final.getJSONObject("checkpoint").getJSONObject("parameters")
                val slot = rows.getJSONObject(rows.keys().next()).getJSONObject("tensor")
                val span = slot.getJSONArray("nativeSpans").getJSONObject(0)
                val target = File(root,"acquisition-span-" + span.getString("sha256"))
                val bytes = read(target, span.getInt("bytes"))
                bytes[0] = (bytes[0].toInt() xor 1).toByte()
                target.writeBytes(bytes)
                require(runCatching { reopen(request,final,root) }.isFailure)
                val denied = runCatching { verify.invoke(null,wire,proof,previous,previousSignature,key.public,root,
                    NexusCreatorSpans.MAX_BYTES) }.exceptionOrNull()
                require(denied?.cause is java.io.IOException)
                if (inference) reject(checkNotNull(previous), checkNotNull(previousSignature))
                println(profile + " passed 4 native checkpoint comparisons; worst CE error=" + worst +
                    "; smallest post-update shift=" + smallestChange + "; altered tensor refused by both readers")
            } finally { temp.deleteRecursively() }
        }
    }
}
