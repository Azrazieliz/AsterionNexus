package com.asterion.nexus

import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/**
 * A separately enrolled native-construction objective. Its evidence is a real
 * learned operator program: exact acquired parameters are bound to each owned
 * edge using the neutral writer's chunk convention. No initializer, model,
 * file, external plan or eligible package is inferred from this lowering.
 * Independent source selection and parent verification live under job locks.
 */
internal object NexusCreatorConstruction {
    private val p = NexusCorpusProtocol
    private const val PREPARATION = "nexus-verified-program-bindings/1"
    private const val COMPONENT = "native-construction"
    private const val STEPS = NexusCreatorCurriculum.STEPS
    private fun hash(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    data class Source(val parent: NexusCreatorOperator.Source, val operatorRequest: String, val operatorDigest: String) {
        init { require(p.sha.matches(operatorRequest) && p.sha.matches(operatorDigest)) }
        fun identity() = parent.identity().put("operatorJob",parent.child).put("component",COMPONENT)
            .put("operatorRequestSha256",operatorRequest).put("operatorDigest",operatorDigest)
        val approval = p.digest(identity())
        val job = approval.let { h -> h.take(8) + "-" + h.substring(8,12) + "-4" + h.substring(13,16) +
            "-b" + h.substring(17,20) + "-" + h.substring(20,32) }.also { require(it != parent.child && it != parent.job) }
    }

    /** Native kind-6 has a domain-separated digest distinct from SHA-256
     * of the raw tensor content. Verify both on one read of the same bytes. */
    private fun native(bytes: ByteArray): String {
        val domain = p.utf8("chunk/v1/") + byteArrayOf(6,0)
        val preamble = ByteBuffer.allocate(16 + domain.size).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(domain.size.toLong()).put(domain).putLong(bytes.size.toLong()).array()
        return hash(p.utf8("ASTERION\u0000SHA256\u0000") + preamble + bytes)
    }

    private fun descriptor(root: File, tensor: JSONObject, shape: JSONArray,
                           spans: MutableMap<String, JSONObject>, check: () -> Unit): Pair<JSONObject, Double> {
        var elements = 1
        require(shape.length() in 1..3)
        for (i in 0 until shape.length()) {
            val width = shape.getInt(i)
            require(width in 1..16384/elements)
            elements *= width
        }
        require(tensor.getString("dtype") == "f32le" && p.canonical(shape) == p.canonical(tensor.getJSONArray("shape")) &&
            tensor.getInt("bytes") == elements * 4)
        val refs = JSONArray()
        val full = MessageDigest.getInstance("SHA-256")
        var remaining = elements * 4
        var energy = 0.0
        val pages = tensor.getJSONArray("nativeSpans")
        for (i in 0 until pages.length()) {
            check()
            val page = pages.getJSONObject(i)
            val sha = page.getString("sha256")
            val digest = page.getString("nativeDigest")
            val size = page.getInt("bytes")
            require(p.sha.matches(sha) && p.sha.matches(digest) && size in 1..remaining && size % 4 == 0)
            val file = File(root,"acquisition-span-" + sha)
            require(file.canonicalFile == file && Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS) &&
                file.length() == size.toLong())
            val data = ByteArray(size)
            DataInputStream(file.inputStream()).use { it.readFully(data); require(it.read() == -1) }
            require(hash(data) == sha && native(data) == digest)
            full.update(data)
            val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            while (b.hasRemaining()) {
                val x = b.float.toDouble()
                require(x.isFinite())
                energy += x * x
            }
            val claim = JSONObject().put("kind",6).put("length",size)
                .put("expectedDigest",digest).put("expectedSha256",sha)
            val previous = spans.put(digest,claim)
            require(previous == null || p.same(previous,claim))
            refs.put(JSONObject().put("kind",6).put("bytes",size).put("chunk",digest))
            remaining -= size
        }
        val sum = p.hex(full.digest())
        require(remaining == 0 && sum == tensor.getString("sha256") && energy.isFinite())
        return JSONObject().put("dtype","<f4").put("shape",shape).put("bytes",elements * 4)
            .put("chunks",refs).put("sha256",sum) to energy / elements
    }

    data class Corpus(val request: JSONObject, val prefix: String, val expected: String, val programDigest: String)

    fun derive(link: Source, requestBytes: ByteArray, resultBytes: ByteArray, root: File,
               signerSha256: String, previousDigest: String, check: () -> Unit): Corpus {
        check()
        require(requestBytes.size in 1..NexusJournalWire.request && resultBytes.size in 1..NexusJournalWire.progress &&
            hash(requestBytes) == link.operatorRequest && hash(resultBytes) == link.operatorDigest &&
            root.isDirectory && root.canonicalFile == root && root.name == "spans" &&
            root.parentFile?.name == link.parent.child && root.parentFile?.parentFile?.name == "nexus-creator-components")
        val request = NexusJournalWire.decode(requestBytes,NexusJournalWire.request)
        val receipt = NexusJournalWire.decode(resultBytes,NexusJournalWire.progress)
        require(p.sha.matches(signerSha256) && p.sha.matches(previousDigest) && NexusCreatorOperator.matches(link.parent,request))
        val checked = NexusCreatorTraining.checkProgress(request,receipt,link.operatorRequest,
            signerSha256,previousDigest,STEPS)
        require(checked.getJSONObject("lastObservation").getBoolean("reportedOrdinalMatches"))
        val task = NexusCreatorOperator.TASK
        val arch = request.getJSONObject("proposal").getJSONObject("architecture")
        val source = arch.getJSONObject("programs").getJSONObject(task)
        val expected = NexusCreatorOperator.proposal(link.parent).getJSONObject("architecture")
            .getJSONObject("programs").getJSONObject(task)
        // Compare parsed representations on both sides: JSON numeric parsers
        // may preserve the same 1e-6 as either a decimal or an exponent.
        require(p.same(p.copy(source),p.copy(expected)))
        val program = p.copy(source)
        val slots = program.getJSONObject("parameters")
        val rows = receipt.getJSONObject("checkpoint").getJSONObject("parameters")
        val changed = receipt.getJSONArray("movedParameters")
        val objective = receipt.getJSONObject("last").getString("objective")
        val names = slots.keys().asSequence().sorted().toList()
        require(p.sha.matches(objective) && names.size == 25 && changed.length() == names.size &&
            (0 until changed.length()).map { changed.getString(it) }.sorted() == names)
        val descriptors = JSONObject()
        val histories = JSONObject()
        val spans = mutableMapOf<String,JSONObject>()
        val energy = mutableMapOf<String,Double>()
        for (slot in names) {
            val name = slot.removePrefix("parameter/")
            val row = rows.getJSONObject(slot)
            val tensor = row.getJSONObject("tensor")
            val history = row.getJSONObject("acquisition")
            require(slot != name && !descriptors.has(name) && row.getInt("step") == STEPS && history.getInt("updates") == STEPS &&
                history.getJSONArray("objectives").let { it.length() == 1 && it.getString(0) == objective } &&
                history.getJSONArray("evidence").let { it.length() == 1 && it.getString(0) == link.parent.digest } &&
                tensor.getString("sha256") == receipt.getJSONObject("tensorSha256").getString(slot))
            val (value,power) = descriptor(root,tensor,slots.getJSONObject(slot).getJSONArray("shape"),spans,check)
            energy[slot] = power
            descriptors.put(name,value)
            histories.put(name,history)
            slots.put(slot,p.copy(value).put("owned_name",name))
        }
        val used = NexusCreatorWeights.check(program,histories,descriptors) { spans.getValue(it.getString("chunk")) }
        require(used.size == names.size)

        // Stratify by measured mean-square rank: avoid learning
        // only the largest tensors. Each selected pair teaches its real
        // consuming operation and its exact acquired descriptor. Never train
        // on random hash strings or score against an evaluation partition.
        val ranked = names.sortedWith(compareByDescending<String> { energy.getValue(it) }.thenBy { it })
        val selected = List(STEPS / 2) { i -> ranked[i * (ranked.lastIndex) / (STEPS / 2 - 1)] }
        val nodes = program.getJSONArray("nodes")
        val examples = mutableListOf<String>()
        for (slot in selected) {
            val references = (0 until nodes.length()).map { nodes.getJSONObject(it) }.filter { node ->
                val inputs = node.getJSONArray("inputs")
                (0 until inputs.length()).any { inputs.getString(it) == slot }
            }
            val node = references.single()
            // Order only changes the presentation of this exact typed
            // object. Prediction windows never contain an expected digest.
            val owned = slots.getJSONObject(slot)
            examples += p.canonical(JSONObject().put("owned_name",owned.getString("owned_name"))
                .put("bytes",owned.get("bytes")).put("dtype",owned.get("dtype")).put("shape",owned.get("shape")))
            examples += p.canonical(node)
        }
        val author = NexusCreatorCurriculum(link.job,"E09",link.approval,1)
        author.add(link.operatorDigest) { n,emit ->
            require(n == examples.size)
            for (row in examples) {
                check()
                val raw = p.utf8(row)
                require(raw.size >= 32 && raw.size == row.length)
                // Anchor at the actual name/shape transition or the operation
                // consuming that weight, not the shared descriptor preamble.
                val start = if (row.contains("\"owned_name\"")) raw.size - 32
                    else (row.indexOf("\"op\"").also { require(it >= 0) } - 5).coerceIn(0,raw.size - 32)
                NexusCreatorExamples.text(raw.copyOfRange(start,start + 32),false,1,emit)
            }
        }
        val enrollment = author.request()
        val body = enrollment.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val digest = p.digest(program)
        val output = p.canonical(program.getJSONObject("outputs"))
        require(output.length >= 92 && output.all { it.code in 32..126 })
        body.put("component",COMPONENT).put("preparation",PREPARATION).put("operatorSource",link.identity())
            .put("constructionProgramDigest",digest).put("constructionSlots",JSONArray(selected))
            .put("acquiredHistorySha256",p.digest(histories))
        return Corpus(enrollment,output.take(28),output.substring(28,92),digest)
    }

    /** Bind all signed, ordered observation hashes to the freshly rederived
     * source before starting another slice. Reopening is not a new grant. */
    fun matches(corpus: Corpus, enrollment: JSONObject): Boolean {
        if (enrollment.getString("schema") != NexusCreatorSpans.SCHEMA ||
            !NexusCreatorTraining.sameSelection(enrollment,corpus.request) ||
            !p.same(p.copy(enrollment.getJSONObject("proposal")),p.copy(corpus.request.getJSONObject("proposal")))) return false
        val rows = enrollment.getJSONArray("samples")
        val expected = corpus.request.getJSONArray("samples")
        return rows.length() == STEPS && expected.length() == STEPS && (0 until STEPS).all { i ->
            val row = rows.getJSONObject(i)
            val actual = expected.getJSONObject(i)
            val pin=NexusSymbolicRequest.sample(corpus.request,actual)
            row.getString("stage") == actual.getString("stage") && row.getString("sampleSha256") == pin.sha &&
                p.integer(row,"sampleBytes",1,NexusJournalWire.SAMPLE.toLong()) == pin.bytes.toLong() &&
                p.canonical(row.getJSONArray("evidence")) == p.canonical(actual.getJSONArray("evidence"))
        }
    }

    data class Receipt(val digest: String, val requestSha: String, val programDigest: String, val step: Int,
                       val staged: Boolean, val historical: Boolean, val loss: Double) {
        val complete get() = step == STEPS && !staged && !historical
        val resumable get() = !complete && !historical
    }
    data class Comparison(val generated: String, val expected: String, val prefix: Int)
    data class Snapshot(val receipt: Receipt?, val comparison: Comparison? = null)
    enum class Action { READ, LEARN, COMPARE }

    fun receipt(link: Source, corpus: Corpus, summary: JSONObject): Receipt {
        val step = p.integer(summary,"step",1,STEPS.toLong()).toInt()
        val digest = summary.getString("digest")
        val requestSha = summary.getString("requestSha256")
        val loss = (summary.get("loss") as Number).toDouble()
        val roots = summary.getJSONArray("originalDigests")
        require(summary.getString("profile") == "E09" && summary.getString("approvalBinding") == link.approval &&
            step % NexusCreatorCurriculum.CHECKPOINT == 0 && summary.get("complete") == (step == STEPS) &&
            roots.length() == 1 && roots.getString(0) == link.operatorDigest &&
            p.sha.matches(digest) && p.sha.matches(requestSha) && loss.isFinite())
        return Receipt(digest,requestSha,corpus.programDigest,step,summary.get("staged") as Boolean,
            summary.get("historical") as Boolean,loss)
    }

    /** Inert text only. This is a byte comparison inside one construction,
     * not a held-out evaluation or permission to compile any output. */
    fun compare(corpus: Corpus, generated: String): Comparison {
        val actual = p.utf8(generated)
        val expected = p.utf8(corpus.expected)
        require(actual.size == 64 && expected.size == 64)
        val n = actual.indices.firstOrNull { actual[it] != expected[it] } ?: actual.size
        return Comparison(generated,corpus.expected,n)
    }
}
