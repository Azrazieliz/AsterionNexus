package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.ln1p
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Lower the private E09 operator-induction objective from an actual, complete
 * non-Creator study. The input is its authenticated graph and numeric trace,
 * NOT the original corpus, a supplied program, a generated grade or a model
 * registry. The training bridge verifies the exact signed parent first.
 * No generated mechanism is executed, installed or considered qualified.
 */
internal object NexusCreatorOperator {
    private val p = NexusCorpusProtocol
    const val TASK = "creator.operator-induction"
    const val COMPONENT = "operator-induction"
    private const val LENGTH = 24
    private const val WIDTH = 12

    // The 16-class Creator head groups operators by function. The precise
    // spelling and ordered dependencies remain in the next-literal target.
    // Unknown operators have no default class; retain that source for review.
    private val families = linkedMapOf(
        "linear" to listOf("linear"), "embedding" to listOf("embedding"),
        "position" to listOf("position_grid"), "attention" to listOf("attention"),
        "rms" to listOf("rms_norm"), "group" to listOf("group_norm"),
        "activation" to listOf("silu"), "sum-difference" to listOf("add","sub"),
        "product-ratio" to listOf("mul","div"), "convolution" to listOf("conv"),
        "deconvolution" to listOf("conv_transpose"), "slice" to listOf("slice"),
        "unit" to listOf("unit_norm"), "layout" to listOf("reshape","transpose"),
        "contraction" to listOf("batch_matmul"), "join" to listOf("concat"))
    private val classIndex = families.values.flatMapIndexed { index, ops -> ops.map { it to index } }.toMap()

    /** The owner-recorded digital-motion lesson demonstrates a real,
     * parameter-free subtraction, using the same operator inventory. */
    internal fun observedSubtractionFamily() = classIndex.getValue("sub")

    // Keep every previous signed trace's operator inventory unchanged.
    // These are layout transformations in the owned multiscale mask path.
    private fun classes(graph: JSONObject): Map<String,Int> =
        if (graph.optString("entry") == "perception" && graph.getJSONObject("outputs").has("mask_logits"))
            classIndex + mapOf("expand" to classIndex.getValue("reshape"),"bilinear" to classIndex.getValue("reshape"))
        else classIndex

    data class Source(val job: String, val profile: String, val binding: String,
                      val digest: String, val requestSha: String) {
        init {
            require(p.uuid.matches(job) && profile in (1..8).map { "E0" + it } &&
                listOf(binding,digest,requestSha).all { p.sha.matches(it) })
        }
        fun identity() = JSONObject().put("schema","nexus.private.operator-source/1")
            .put("parentJob",job).put("parentProfile",profile).put("parentApprovalBinding",binding)
            .put("parentDigest",digest).put("parentRequestSha256",requestSha)
        val approval = p.digest(identity())
        // Digest of the signed selection including its random job UUID.
        // Set the version and variant bits required by Files' UUID wire.
        // A cancelled grant can only return to this same enrollment.
        val child = approval.let { h ->
            h.take(8) + "-" + h.substring(8,12) + "-4" + h.substring(13,16) + "-a" +
                h.substring(17,20) + "-" + h.substring(20,32)
        }.also { require(it != job) }
    }

    fun eligible(request: JSONObject): Boolean {
        if (request.getString("schema") != NexusCreatorSpans.SCHEMA ||
            request.getString("profile") !in (1..8).map { "E0" + it }) return false
        val authority = request.getJSONObject("authority")
        NexusCreatorSpans.maximum(request)
        if (authority.optString("partition") != "construction" || authority.opt("learningAllowed") != true ||
            authority.opt("sealedTruth") != false)
            return false
        val arch = request.getJSONObject("proposal").getJSONObject("architecture")
        val src = arch.getJSONObject("source")
        val programs = arch.getJSONObject("programs")
        val graph = programs.optJSONObject(src.optString("task")) ?: return false
        if (graph.optString("entry") == "perception" &&
            (request.getString("profile") != "E08" || src.optString("task") != "perception.subject-mask" ||
                src.optString("partition") != "construction" || src.optString("imageScope") != "image" ||
                src.optString("maskScope") != "subject" ||
                // Compare both on the same JSON round trip. A stored 1.0E-5
                // may reopen as 0.00001; the signed bytes remain unchanged.
                !p.same(p.copy(graph),p.copy(NexusCreatorPerception.graph(JSONObject(),JSONArray()))))) return false
        val admitted = classes(graph)
        val nodes = graph.getJSONArray("nodes")
        return src.optString("author") == "asterion-developed" &&
            src.optString("purpose") == "private-component-study" &&
            src.optString("preparation") == "nexus-direct-originals/1" && p.sha.matches(src.optString("approvalBinding")) &&
            arch.getString("profile") == request.getString("profile") &&
            programs.length() == 1 && graph.getString("origin") == "asterion-developed" &&
            nodes.length() in 1..64 && (0 until nodes.length()).all {
                nodes.getJSONObject(it).getString("op") in admitted
            }
    }

    private fun elements(shape: JSONArray): Int {
        require(shape.length() in 1..8)
        return (0 until shape.length()).fold(1) { count, i ->
            val n = shape.getInt(i)
            require(n in 1..16384/count)
            count*n
        }
    }

    private fun hash(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** Entries are sums, never an invented average for a parameter-free op.
     * Each component uses sign(x) log(1+|x|); absence means an empty sum. */
    private class Moment {
        val x = DoubleArray(8)
        fun collect(row: JSONObject, shape: JSONArray, root: File, check: () -> Unit) {
            val size = elements(shape)
            val updates = row.getInt("step")
            val lineage = row.getJSONObject("acquisition")
            require(updates in 1..16 && lineage.getInt("updates") == updates &&
                lineage.getJSONArray("evidence").length() > 0 && lineage.getJSONArray("objectives").length() > 0)
            x[0] += 1.0; x[1] += size.toDouble(); x[7] += updates.toDouble()
            for ((role,width) in listOf("tensor" to 4, "first" to 8, "second" to 8)) {
                val slot = row.getJSONObject(role)
                require(slot.getString("dtype") == (if (width == 4) "f32le" else "f64le") &&
                    p.canonical(slot.getJSONArray("shape")) == p.canonical(shape) && slot.getInt("bytes") == size * width)
                val pages = slot.getJSONArray("nativeSpans")
                val full = MessageDigest.getInstance("SHA-256")
                var remaining = size * width
                for (i in 0 until pages.length()) {
                    check()
                    val page = pages.getJSONObject(i)
                    val key = page.getString("sha256")
                    val n = page.getInt("bytes")
                    require(p.sha.matches(key) && n in 1..remaining && n % width == 0)
                    val file = File(root,"acquisition-span-" + key)
                    require(file.canonicalFile == file && Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS) &&
                        file.length() == n.toLong())
                    val data = ByteArray(n)
                    DataInputStream(file.inputStream()).use { it.readFully(data); require(it.read() == -1) }
                    require(hash(data) == key)
                    full.update(data)
                    val values = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                    while (values.hasRemaining()) {
                        val value = if (width == 4) values.float.toDouble() else values.double
                        require(value.isFinite())
                        when (role) {
                            "tensor" -> { x[2] += value; x[3] += value * value; x[4] += abs(value) }
                            "first" -> x[5] += value
                            "second" -> { require(value >= 0.0); x[6] += value }
                        }
                    }
                    remaining -= n
                }
                require(remaining == 0 && p.hex(full.digest()) == slot.getString("sha256"))
            }
            require(x.all(Double::isFinite))
        }
        fun features() = x.map { sign(it) * ln1p(abs(it)) }
    }

    private data class Event(val term: String, val family: Int, val tests: List<Int>,
                             val resources: List<Double>, val parameter: List<Double>) {
        val context = listOf((family + 1)/16.0) + resources +
            listOf(parameter[0],parameter[1],parameter[3],parameter[6])
    }

    private fun events(graph: JSONObject, progress: JSONObject, root: File, check: () -> Unit): List<Event> {
        val admitted = classes(graph)
        val rows = progress.getJSONObject("checkpoint").getJSONObject("parameters")
        val params = graph.getJSONObject("parameters")
        val inputs = graph.getJSONObject("inputs")
        val outputs = graph.getJSONObject("outputs")
        val nodes = graph.getJSONArray("nodes")
        val named = outputs.keys().asSequence().map { outputs.getString(it) }.toSet()
        require(params.length() in 1..64 && rows.keys().asSequence().toSet() == params.keys().asSequence().toSet())
        val extents = mutableMapOf<String, JSONArray>()
        val refs = mutableMapOf<String, String>()
        fun references(edges: JSONObject, prefix: String) {
            edges.keys().asSequence().sorted().forEachIndexed { index, key ->
                require(key !in refs)
                refs[key] = prefix + index
                extents[key] = edges.getJSONObject(key).getJSONArray("shape")
            }
        }
        references(inputs,"i")
        references(params,"p")
        val seen = mutableSetOf<String>()
        val out = ArrayList<Event>()
        for (i in 0 until nodes.length()) {
            check()
            val node = nodes.getJSONObject(i)
            val op = node.getString("op")
            val family = admitted.getValue(op)
            val id = node.getString("id")
            val shape = node.getJSONArray("shape")
            val edges = node.getJSONArray("inputs")
            val args = List(edges.length()) { edges.getString(it) }
            require(id !in refs && args.all { it in refs })
            val slots = args.distinct().filter { params.has(it) }
            val weights = Moment()
            for (name in slots) {
                val row = rows.getJSONObject(name)
                require(row.getJSONObject("tensor").getString("sha256") == progress.getJSONObject("tensorSha256").getString(name))
                weights.collect(row, extents.getValue(name), root, check)
                seen += name
            }
            val tests = listOf(args.any { inputs.has(it) }, slots.isNotEmpty(),
                args.any { !params.has(it) && !inputs.has(it) }, id in named, args.size > 1,
                args.any { !params.has(it) && extents.getValue(it).toString() != shape.toString() },
                node.getJSONObject("attrs").length() > 0, shape.length() > 3).map { if (it) 1 else 0 }
            val resources = listOf(
                args.filterNot { params.has(it) }.sumOf { elements(extents.getValue(it)) * 4.0 },
                elements(shape) * 4.0,
                weights.x[1] * 20.0 // verified f32 weights and two f64 moments
            ).map { ln1p(it) }
            val term = op + args.joinToString(",", "(", ")") { refs.getValue(it) } + ":" + shape.toString() + ";"
            out += Event(term, family, tests, resources, weights.features())
            extents[id] = shape
            refs[id] = "v" + i
        }
        require(seen.size == params.length() && named.all { refs[it]?.startsWith("v") == true })
        return out
    }

    private fun tensor(shape: List<Int>, values: List<Number>, kind: String = "f32le"): JSONObject {
        require(shape.fold(1, Int::times) == values.size && values.all { it.toFloat().isFinite() })
        return JSONObject().put("shape", JSONArray(shape)).put("dtype",kind).put("values",JSONArray(values))
    }

    /** Infer the next observed instruction literal and applicable structural
     * checks, byte extents and actual parameter statistics. No raw target
     * instruction or future parameter is exposed via the native memory port. */
    private fun examples(events: List<Event>, digest: String, source: JSONObject): JSONArray {
        val chars = mutableListOf<Int>()
        val owners = mutableListOf<Int>()
        events.forEachIndexed { index, event ->
            for (literal in event.term) { require(literal.code in 32..126); chars += literal.code + 8; owners += index }
        }
        val count = NexusCreatorCurriculum.STEPS
        require(chars.size >= LENGTH + count)
        val starts = List(count) { i -> 1 + (chars.size - LENGTH - 1) * i / (count - 1) }
        source.put("starts",JSONArray(starts)).put("instructionCount",events.size)
        val samples = JSONArray()
        for (start in starts) {
            val end = start + LENGTH
            val window = owners.subList(start,end).map { events[it] }
            val first = owners[start]
            val previous = (first-4 until first).flatMap { i -> if (i < 0) List(8) { 0.0 } else events[i].context }
            val fields = JSONObject().put("terms", tensor(listOf(1,LENGTH),chars.subList(start-1,end-1),"int32"))
                .put("native",tensor(listOf(1,4,8),previous))
                .put("targets",tensor(listOf(1,LENGTH), chars.subList(start,end),"int32"))
                .put("family",tensor(listOf(1,LENGTH),window.map { it.family },"int32"))
                .put("obligations",tensor(listOf(1,LENGTH,8),window.flatMap { it.tests }))
                .put("resource_prediction",tensor(listOf(1,LENGTH,3),window.flatMap { it.resources }))
                .put("parameters",tensor(listOf(1,LENGTH,8),window.flatMap { it.parameter }))
            samples.put(JSONObject().put("stage","stage-0").put("evidence",JSONArray().put(digest)).put("fields",fields))
        }
        return samples
    }

    // Append the actual four biased prediction heads to the shared hidden
    // state, matching Files portable.lower("creator") exactly. No logits,
    // initialized weights or family label is accepted from a caller.
    private fun heads(arch: JSONObject, graph: JSONObject) {
        val declarations = arch.getJSONObject("parameters")
        val params = graph.getJSONObject("parameters")
        val nodes = graph.getJSONArray("nodes")
        val outputs = graph.getJSONObject("outputs")
        val last = nodes.getJSONObject(nodes.length() - 1)
        require(last.getString("id") == outputs.getString("logits") && last.getString("op") == "linear" &&
            last.getJSONArray("inputs").getString(1) == "parameter/program.logits.weight")
        val state = last.getJSONArray("inputs").getString(0)
        fun parameter(key: String, shape: List<Int>, initializer: JSONObject): String {
            val name = "parameter/" + key
            require(!params.has(name) && !declarations.has(name))
            val spec = JSONObject().put("shape",JSONArray(shape)).put("dtype","f32le")
            params.put(name,spec)
            declarations.put(name,p.copy(spec).put("trainable",true).put("initializer",initializer))
            return name
        }
        fun node(op: String, args: List<String>, width: Int): String {
            val id = "value/" + nodes.length().toString().padStart(8,'0')
            nodes.put(JSONObject().put("id",id).put("op",op).put("inputs",JSONArray(args))
                .put("shape",JSONArray(listOf(1,LENGTH,width))).put("attrs",JSONObject()))
            return id
        }
        fun projection(key: String, width: Int): String {
            val range = sqrt(6.0 / (width + WIDTH))
            val weight = parameter(key + ".weight",listOf(width,WIDTH),
                JSONObject().put("kind","uniform").put("low",-range).put("high",range))
            val bias = parameter(key + ".bias",listOf(width),JSONObject().put("kind","constant").put("value",0))
            return node("linear",listOf(state,weight,bias),width)
        }
        outputs.put("obligations",projection("obligation",8))
            .put("family",projection("family",16))
            .put("resource_prediction",node("softplus",listOf(projection("cost",3)),3))
            .put("parameters",projection("parameter",8))
        graph.put("entry","creator")
    }

    /** Only the host passes enrolled bytes; checks below bind every label
     * source to the same parent verified by Java/JNI and the Keystore head. */
    fun author(parent: Source, signedRequest: ByteArray, signedResult: ByteArray,
               root: File, check: () -> Unit): JSONObject {
        check()
        require(signedRequest.size in 1..NexusJournalWire.request && signedResult.size in 1..NexusJournalWire.progress &&
            hash(signedRequest) == parent.requestSha && hash(signedResult) == parent.digest)
        require(root.canonicalFile == root && root.isDirectory && root.name == "spans" &&
            root.parentFile?.name == parent.job && root.parentFile?.parentFile?.name == "nexus-creator-components")
        val request = NexusJournalWire.decode(signedRequest,NexusJournalWire.request)
        val result = NexusJournalWire.decode(signedResult,NexusJournalWire.progress)
        val original = request.getJSONObject("proposal").getJSONObject("architecture")
        val origin = original.getJSONObject("source")
        require(eligible(request) && request.getString("job") == parent.job && request.getString("profile") == parent.profile &&
            origin.getString("approvalBinding") == parent.binding && result.getString("job") == parent.job &&
            result.getString("profile") == parent.profile && result.getString("requestSha256") == parent.requestSha &&
            result.getString("sourceRevision") == parent.requestSha && result.get("complete") == true &&
            result.get("acquisitionPerformed") == true && result.get("gradientMovement") == true &&
            result.get("sealedTruthConsumed") == false && result.get("accepted") == false && result.get("qualityVerified") == false &&
            result.get("canonicalWrite") == false && result.get("packageCreated") == false &&
            NexusCreatorTraining.observation(request,result,16).getBoolean("reportedOrdinalMatches"))
        val actual = original.getJSONObject("programs").getJSONObject(origin.getString("task"))
        val trace = events(actual,result,root,check)
        val proposal = proposal(parent)
        val source = proposal.getJSONObject("architecture").getJSONObject("source")
        source.put("opClasses",JSONObject(classes(actual)))
        val samples = examples(trace,parent.digest,source)
        val authority = JSONObject().put("partition","construction").put("learningAllowed",true)
            .put("sealedTruth",false).put("originals",JSONArray().put(parent.digest))
        return JSONObject().put("schema","asterion.initial-native-acquisition/1").put("job",parent.child)
            .put("profile","E09").put("authority",authority).put("proposal",proposal).put("samples",samples)
    }

    /** Testable, evidence-free topology. It is not a request or a file. */
    internal fun proposal(parent: Source): JSONObject {
        val proposal = NexusCreatorCurriculum(parent.child,"E09",parent.approval,1).creatorProgram()
        val arch = proposal.getJSONObject("architecture")
        val source = arch.getJSONObject("source")
        val old = source.getString("task")
        val graph = arch.getJSONObject("programs").getJSONObject(old)
        heads(arch,graph)
        arch.put("programs",JSONObject().put(TASK,graph))
        fun contract(label: String) = JSONObject().put("semantic_id",TASK + "." + label)
            .put("native_type","tensor").put("schema_revision","1")
        val ports = JSONObject()
        for (port in graph.getJSONObject("outputs").keys()) ports.put(port,contract(port))
        val boundary = JSONObject().put("owner_revision","self").put("numeric_policy","strict-reference-v1")
            .put("effects",JSONArray()).put("outputs",ports)
            .put("inputs",JSONObject().put("tokens",contract("terms")).put("native",contract("prior-operations")))
        arch.put("boundaries",JSONObject().put(TASK,boundary))
        source.put("task",TASK).put("component",COMPONENT).put("preparation","nexus-verified-operator-trace/1")
            .put("contextEncoding","four-prior-operators-left-zero-padded/1").put("traceSource",parent.identity())
            .put("classOrder",JSONArray(families.keys.toList())).put("opClasses",JSONObject(classIndex))
            .put("obligationApplicability", JSONArray(listOf("external-input","owned-parameter","prior-result",
                "boundary-output","multi-operand","extent-change","attribute-domain","spatial-rank")))
            .put("log1pResourceBytes",JSONArray(listOf("inputs-excluding-slots","output","weight-and-adam")))
            .put("signedLog1pParameterSums",JSONArray(listOf("slots","elements","weight","square","magnitude",
                "first-moment","second-moment","updates")))
        val stage = proposal.getJSONObject("acquisition").getJSONArray("stages").getJSONObject(0)
        val objectives = JSONArray()
        for (port in listOf("logits","family","obligations","resource_prediction","parameters")) {
            val categorical = port == "logits" || port == "family"
            val objective = JSONObject().put("kind",if (categorical) "cross_entropy" else "mse")
                .put("output",port).put("target",if (port == "logits") "targets" else port).put("weight",1)
            if (categorical) objective.put("class_axis",2).put("ignore_index",-100)
            objectives.put(objective)
        }
        stage.put("entry",TASK).put("inputs",JSONObject().put("tokens","terms").put("native","native"))
            .put("objectives",objectives)
        return proposal
    }

    /** Check the signed identity and sample scope before resuming *or*
     * showing a prior selection. A staged orphan also has to match. */
    fun matches(parent: Source, enrollment: JSONObject): Boolean {
        if (enrollment.getString("schema") != NexusCreatorSpans.SCHEMA ||
            enrollment.getString("job") != parent.child || enrollment.getString("profile") != "E09") return false
        val arch = enrollment.getJSONObject("proposal").getJSONObject("architecture")
        val source = arch.getJSONObject("source")
        val authority = enrollment.getJSONObject("authority")
        val evidence = JSONArray().put(parent.digest)
        val rows = enrollment.getJSONArray("samples")
        return source.getString("approvalBinding") == parent.approval && source.getString("task") == TASK &&
            source.getString("component") == COMPONENT && source.getString("preparation") == "nexus-verified-operator-trace/1" &&
            p.same(source.getJSONObject("traceSource"),parent.identity()) && arch.getString("profile") == "E09" &&
            arch.getJSONObject("programs").getJSONObject(TASK).getString("entry") == "creator" &&
            authority.getString("partition") == "construction" && authority.get("learningAllowed") == true &&
            authority.get("sealedTruth") == false && NexusCreatorSpans.maximum(enrollment) == NexusCreatorSpans.LEGACY_BYTES &&
            p.canonical(authority.getJSONArray("originals")) == p.canonical(evidence) &&
            rows.length() == NexusCreatorCurriculum.STEPS && (0 until rows.length()).all {
                val row = rows.getJSONObject(it)
                row.getString("stage") == "stage-0" &&
                    p.canonical(row.getJSONArray("evidence")) == p.canonical(evidence)
            }
    }
}
