package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID

/** Select one complete, signed observation per Creator stage. Only this
 * pinned graph and native initializers may supply operators or parameters.
 * No generated lessons, image features, pre-tokenized answers or K06 truth. */
internal object NexusCreatorIntake {
    const val ASSET = "asterion/creator-graphs-v1.json"
    const val TEMPLATE = "517aa099d78380aaa24d63c65fb755a0704d37dc810104224fca23514d832409"
    const val GRAPH_BYTES = 239330
    /** Legacy exact graph stays available to resume old signed journals.
     * New complete local acquisition may use the higher-capacity topology
     * only when there is no incompatible retained learned predecessor. */
    enum class Graph(val id:String,val asset:String,val sha:String,val bytes:Int,val side:Int=8,val audioSamples:Int=256,
                     val bankParameters:Long,val largestStageParameters:Long){
        LEGACY("nexus.creator.raw.v1",ASSET,TEMPLATE,GRAPH_BYTES,bankParameters=18819,largestStageParameters=13648),
        // Preserve the exact earlier topology for signed journal recovery.
        // Its wider hidden state was incorrectly tied to the four labels.
        HISTORICAL_WIDE("nexus.creator.native-32.v2","asterion/creator-graphs-v2.json",
            "40f3bd1404daa20df8d9bb7d042db74860ae99b23c88449152cc6455a417b34e",352438,bankParameters=379299,largestStageParameters=265408),
        SEMANTIC("nexus.creator.native-32.v3","asterion/creator-graphs-v3.json",
            "72abb632fe6ae0ae2956ab834234b562faf12c46aa8ff05c253735285771989c",352464,bankParameters=378375,largestStageParameters=265408),
        DETAIL("nexus.creator.native-detail.v4","asterion/creator-graphs-v4.json",
            "b9666fad68a34d793017d934b3810b4a8a019bf01dddd03abfb8644d40258624",399980,64,2048,1346415,901696),
        LARGE_SEMANTIC("nexus.creator.native-semantic.v5","asterion/creator-graphs-v5.json",
            "5359adef7ddc179b9f1bf33575beac212cd8e9510936e434e47884d27d5530f7",800489,64,2048,107222591,56759808),
        LARGE_CONSTRUCTION("nexus.creator.native-construction.v6","asterion/creator-graphs-v6.json",
            "a6be8c914fd3ae895eb42258900892aaf27e1ac6266bf436872db7473bacb069",1380896,64,2048,477485919,251224832),
        FRONTIER("nexus.creator.native-frontier.v7","asterion/creator-graphs-v7.json",
            "614086e3b17c167240a0bbce5be19bf5dfb7ceb24fcd68cd094a14b665099988",1771124,64,2048,1128766303,596985856),
        DEEP_CONSTRUCTION("nexus.creator.native-deep-semantic.v8","asterion/creator-graphs-v8.json",
            "07d9b6d246677cb087a3917d89915c3787b1408a7cfdac3f9c740dfd2e0f2db8",1969952,64,2048,2748079199,1435606528),
        SPECIALIST_FOUNDATION("nexus.creator.native-specialist-foundation.v9","asterion/creator-graphs-v9.json",
            "d030639738666f5e9d75af257669c8206800919d26f3b90dc674f7ed4c2060d8",2358890,64,2048,5703732831,2913425408),
        STUDIO_CONSTRUCTION("nexus.creator.native-studio-construction.v10","asterion/creator-graphs-v10.json",
            "c95e3bd4570a441692c46d99123abeb14c131a120c4f85732256be67dce91c4b",2553697,64,2048,13433197151,6778141696);
        val detailObservation get()=this>=DETAIL
        val semanticCapacity get()=this>=SEMANTIC
        // Exact parameter bank distinct from the largest actual acquired
        // component graph. Two full saves are a conservative provisioning
        // estimate before reuse; live native admission remains independent.
        val storageEstimate get()=Math.multiplyExact(bankParameters,40L)+2L*bytes
        val activeWorkingFloor get()=Math.multiplyExact(largestStageParameters,8L)
        val pagedWorkingEstimate get()=NexusPagedTextCapacity.estimate(asset)
        val minimumWorkingEstimate get()=minOf(activeWorkingFloor,pagedWorkingEstimate)
        companion object{
            fun profile(id:String)=entries.singleOrNull{it.id==id}
                ?:error("Unknown acquired Creator graph profile: $id")
            fun frozen(value:JSONObject)=value.optString("graphProfile").takeIf{it.isNotBlank()}?.let(::profile)?:LEGACY
            fun fresh(storage:Long,working:Long)=entries.lastOrNull{it.detailObservation&&it.storageEstimate<=storage&&it.minimumWorkingEstimate<=working}?:DETAIL
            /** The first automatic course learns a complete existing detail
             * topology before attempting much larger capacity. Resource
             * admission still applies; no later graph or growth is prohibited. */
            fun initial(storage:Long,working:Long):Graph?=entries.firstOrNull{
                it.detailObservation&&it.storageEstimate<=storage&&it.minimumWorkingEstimate<=working
            }
        }
    }
    private const val CONTEXT = 96
    private const val CAPACITY = 256
    private val p = NexusCorpusProtocol
    val roles = listOf("native-construction", "operator-induction", "source-image", "source-audio",
        "source-video", "source-geometry", "source-text", "architecture-synthesis")
    val media = listOf("image", "audio", "video")
    private fun shapes(graph:Graph)=listOf(listOf(1,4,graph.side,graph.side), listOf(1,2,graph.audioSamples), listOf(1,4,4,graph.side,graph.side))
    private fun size(shape: List<Int>) = shape.fold(1) { n, d -> Math.multiplyExact(n,d) }
    fun bytes(i: Int,graph:Graph=Graph.LEGACY) = Math.multiplyExact(4,size(shapes(graph)[i]))
    fun hash(raw: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
    internal fun mediaDescription(index:Int,raw:ByteArray,graph:Graph=Graph.LEGACY):JSONObject {
        require(bytes(index,graph)==raw.size)
        return JSONObject().put("dtype","f32le").put("shape",JSONArray(shapes(graph)[index])).put("sha256",hash(raw))
    }
    data class Source(val reference: String, val raw: ByteArray)

    /** Resolve an explicitly unordered selection by the signed content, never
     * the provider's listing order, extension or filename. The ordered URI
     * vector must be identical to manual intake for the same three files. */
    internal fun mediaOrder(inputs: List<Source>, roots: Map<String, String>,graph:Graph=Graph.LEGACY): List<Int> {
        require(inputs.size == media.size && inputs.map { it.reference }.distinct().size == media.size)
        val byDigest = inputs.indices.associateBy { hash(inputs[it].raw) }
        require(byDigest.size == media.size)
        return media.mapIndexed { i, role ->
            val index = requireNotNull(byDigest[roots.getValue(role)]) { "No exact signed $role original in the selection" }
            require(inputs[index].raw.size == bytes(i,graph)) { "Wrong signed $role extent" }
            index
        }.also { require(it.distinct().size == inputs.size) }
    }
    data class Pin(val job: String, val binding: String, val derivative: String)
    private data class Bank(val pin: Pin, val pages: JSONArray, val assets: JSONObject, val roots: JSONArray)

    private fun JSONObject.exact(vararg names: String) = require(keys().asSequence().toSet() == names.toSet())
    private fun tensor(shape: List<Int>, values: JSONArray, token: Boolean = false): JSONObject {
        require(values.length() == size(shape))
        for (i in 0 until values.length()) {
            val x = values.get(i)
            require(if (token) x is Int && x in 0..263 else x is Number && x.toFloat().isFinite())
        }
        return JSONObject().put("shape", JSONArray(shape)).put("dtype", if (token) "int32" else "f32le")
            .put("values", values)
    }
    private fun tokens(text: String): List<Int> {
        require(text.isNotBlank() && p.utf8(text).toString(Charsets.UTF_8) == text)
        return p.utf8(text).map { (it.toInt() and 255) + 8 }
    }
    private fun padded(ids: List<Int>, n: Int, label: Boolean = false): JSONObject {
        require(ids.size <= n)
        val values = JSONArray(ids + List(n - ids.size) { if (label) -100 else 0 })
        return tensor(listOf(1, n), values, !label)
    }
    private fun construction(tree: JSONObject, brief: String): String {
        tree.exact("derivative", "root", "nodes")
        val type = tree.get("derivative") as String
        require(type.matches(Regex("K0[1-7]")) && brief.startsWith("$type:") && brief.drop(4).isNotBlank())
        val nodes = tree.getJSONArray("nodes")
        require(tree.get("root") == 0 && nodes.length() in 3..1024)
        val root = nodes.getJSONObject(0)
        require(root.get("kind") == "object" && root.get("id") == 0)
        val entries = root.getJSONArray("entries")
        require(entries.length() >= 2)
        val reference = (0 until entries.length()).map(entries::getJSONObject).single { it.get("key") == "derivative" }
        val index = reference.get("value") as Int
        val node = nodes.getJSONObject(index)
        require(node.get("id") == index && node.get("kind") == "string" && node.get("value") == type)
        // Files independently checks the entire ordered, typed, connected tree.
        return type
    }
    private fun scene(raw: String, fields: JSONObject) {
        val scene = NexusCreatorApproval.document(raw)
        scene.exact("labels","fields","adjacency","valid")
        val valid = scene.getJSONArray("valid")
        val mask = (0 until valid.length()).map { (valid.get(it) as Number).toDouble() }
        require(mask.any { it == 1.0 } && mask.all { it == 1.0 || it == 0.0 })
        fields.put("labels", tensor(listOf(1,4,16), scene.getJSONArray("labels"), true))
            .put("fields", tensor(listOf(1,4,16), scene.getJSONArray("fields")))
            .put("adjacency", tensor(listOf(1,4,4), scene.getJSONArray("adjacency")))
            .put("valid", tensor(listOf(1,4), valid))
    }
    private fun induction(raw: JSONObject, count: Int, fields: JSONObject) {
        raw.exact("family","obligations","parameters","resource_prediction")
        for ((key, width) in listOf("family" to 0, "obligations" to 4, "parameters" to 8, "resource_prediction" to 3)) {
            val shape = if (width == 0) listOf(1,CAPACITY) else listOf(1,CAPACITY,width)
            val values = raw.getJSONArray(key)
            fields.put(key, tensor(shape, values))
            if (key == "family") for (i in 0 until CAPACITY) {
                val n = values.get(i) as Int
                require(if (i < count) n in 0..15 else n == -100)
            }
            if (key == "resource_prediction") for (i in 0 until values.length())
                require((values.get(i) as Number).toDouble() >= 0.0)
        }
    }

    private fun open(inputs: List<Source>, approval: NexusCreatorApproval): Bank {
        val shapes=shapes(approval.graph)
        require(inputs.size == media.size && inputs.all { it.reference.isNotBlank() } &&
            inputs.map { it.reference }.distinct().size == media.size)
        val pages = JSONArray()
        var derivative = ""
        for ((i, role) in roles.withIndex()) {
            val lesson = NexusCreatorApproval.document(approval.lessons.getValue(role))
            if(i==0&&lesson.getString("schema")==NexusCreatorFullPair.BUNDLE){
                lesson.exact("schema","role","pairs")
                val pairs=lesson.getJSONArray("pairs")
                require(pairs.length()==NexusCreatorFullPair.profiles.size)
                val kinds=mutableSetOf<String>();val sources=mutableSetOf<String>();val works=mutableSetOf<String>()
                for(ordinal in 0 until pairs.length()){
                    val row=pairs.getJSONObject(ordinal)
                    row.exact("brief","answer","sourceSha256","workSha256","receiptSha256")
                    val context=NexusCreatorApproval.document(row.getString("brief"))
                    val tree=NexusCreatorApproval.document(row.getString("answer"))
                    val kind=tree.getString("derivative")
                    require(kind in NexusCreatorFullPair.profiles&&kinds.add(kind)&&tree.getInt("root")==0&&tree.getJSONArray("nodes").length()>=12)
                    require(context.has("task")&&p.sha.matches(row.getString("receiptSha256")))
                    val source=row.getString("sourceSha256");val work=row.getString("workSha256")
                    require(p.sha.matches(source)&&p.sha.matches(work)&&sources.add(source)&&works.add(work)&&
                        source in approval.teachingLineage&&work in approval.teachingLineage)
                    pages.put(JSONObject().put("stage","stage-0").put("fields",JSONObject().put("constructorOrdinal",ordinal))
                        .put("evidence",JSONArray().put(approval.roots.getValue(role))))
                }
                require(kinds==NexusCreatorFullPair.profiles.toSet())
                derivative="K01-K06"
                continue
            }
            val keys = listOf("schema", "role", "brief", "answer") + when (i) {
                1 -> listOf("induction")
                in 2..5 -> listOf("source")
                else -> emptyList()
            }
            lesson.exact(*(if(i==0&&lesson.getString("schema")==NexusCreatorScopedFeedback.LESSON)keys+"scope" else keys).toTypedArray())
            val brief = lesson.get("brief") as String
            val answer = lesson.get("answer") as String
            val target = NexusCreatorApproval.document(answer)
            require(target.length() > 0)
            if(i==0 && (lesson.getString("schema") in setOf("asterion.creator-full-construction-lesson/1","asterion.creator-full-construction-lesson/2",NexusCreatorScopedFeedback.LESSON))){
                // Only raw signed context and exact typed answer are retained.
                // Files independently serializes and tokenizes the full pair.
                val type=target.getString("derivative")
                require(type.matches(Regex("K0[1-7]"))&&target.getInt("root")==0&&target.getJSONArray("nodes").length()>=12)
                derivative=type
                pages.put(JSONObject().put("stage","stage-0").put("fields",JSONObject())
                    .put("evidence",JSONArray().put(approval.roots.getValue(role))))
                continue
            }
            val context = listOf(1) + tokens(brief) + 2
            val ids = tokens(answer)
            require(context.size <= CONTEXT && ids.size < CAPACITY)
            val fields = JSONObject().put(if (i == 1) "terms" else "tokens", padded(listOf(1) + ids, CAPACITY))
                .put("targets", padded(ids + 2, CAPACITY, true))
            val evidence = JSONArray()
            val page = JSONObject().put("stage", "stage-$i").put("fields", fields).put("evidence", evidence)
            if (role == "source-text") {
                page.put("creatorText", brief)
                evidence.put(approval.roots.getValue("text"))
            } else fields.put(if (i == 7) "architecture_brief" else "brief_tokens", padded(context, CONTEXT))
            evidence.put(approval.roots.getValue(role))
            when (i) {
                0 -> derivative = construction(target, brief)
                1 -> induction(lesson.getJSONObject("induction"), ids.size + 1, fields)
                in 2..4 -> {
                    val j = i - 2
                    val raw = inputs[j].raw
                    val digest = approval.roots.getValue(media[j])
                    val source = lesson.getJSONObject("source")
                    source.exact("dtype","shape","sha256")
                    require(raw.size == bytes(j,approval.graph) && hash(raw) == digest && source.get("sha256") == digest &&
                        source.get("dtype") == "f32le" && source.getJSONArray("shape").toString() == JSONArray(shapes[j]).toString())
                    val buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                    val values = JSONArray()
                    while (buffer.hasRemaining()) {
                        val value = buffer.float
                        require(value in -1f..1f)
                        values.put(value.toDouble())
                    }
                    fields.put("media", tensor(shapes[j], values))
                    evidence.put(digest)
                }
                5 -> {
                    scene(lesson.get("source") as String, fields)
                    evidence.put(approval.roots.getValue("geometry"))
                }
            }
            pages.put(page)
        }
        val retained = JSONObject().put("lessons", JSONObject(approval.lessons))
            .put("declaredBoundaries", JSONArray(listOf(approval.limits)))
        val assets = JSONObject().put("tokenizer", JSONObject().put("merges", JSONArray())).put("initialCreator", retained)
        val roots = JSONArray(approval.roots.values.sorted())
        val binding = p.digest(JSONObject().put("schema","nexus.creator.local-evidence/1").put("profile","E09")
            .put("scope",approval.scopeSha).put("template",approval.graph.sha)
            .put("references",JSONArray(inputs.map { p.digest(it.reference) })).put("originals",roots))
        val id = ByteArray(16) { i -> binding.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
        id[6] = ((id[6].toInt() and 15) or 64).toByte()
        id[8] = ((id[8].toInt() and 63) or 128).toByte()
        return Bank(Pin(ByteBuffer.wrap(id).run { UUID(long, long) }.toString(), binding, derivative), pages, assets, roots)
    }
    fun inspect(inputs: List<Source>, approval: NexusCreatorApproval) = open(inputs, approval).pin
    fun request(asset: ByteArray, inputs: List<Source>, approval: NexusCreatorApproval, approved: Pin): JSONObject {
        val selectedGraph=Graph.entries.singleOrNull{asset.size==it.bytes&&hash(asset)==it.sha}
            ?:error("Creator graph is not an exact owned source template")
        require(selectedGraph==approval.graph){"Creator graph differs from its exact signed lesson template"}
        val bank = open(inputs, approval)
        require(approved == bank.pin)
        val template = JSONObject(asset.toString(Charsets.UTF_8))
        val architecture = template.getJSONObject("architecture")
        require(architecture.getJSONObject("source").getJSONObject("creatorProfile").getString("id")==selectedGraph.id)
        architecture.getJSONObject("source").put("ownedAssets", bank.assets).put("approvalBinding", approved.binding)
        val stages=template.getJSONArray("stages")
        val blueprint=NexusCreatorApproval.document(approval.lessons.getValue("native-construction"))
            .getString("schema") in setOf("asterion.creator-full-construction-lesson/2",NexusCreatorScopedFeedback.LESSON,NexusCreatorFullPair.BUNDLE)
        // A full semantic Blueprint job spends the available study updates
        // on its construction head after reserving one actual update for
        // each of the seven other independently owned roles. Earlier signed
        // lessons retain the exact historical equal-weight schedule.
        if(blueprint)stages.getJSONObject(0).put("weight",16-(roles.size-1))
        val plan = JSONObject().put("steps", 16).put("checkpoint_every", approval.checkpoint)
            .put("seed", approved.binding.take(12).toLong(16)).put("learning_rate", 0.001)
            .put("weight_decay", 0.01).put("gradient_clip", 1.0).put("maximum_sample_bytes", 1 shl 20)
            .put("device", "cpu").put("stages", stages)
        return JSONObject().put("schema", "asterion.initial-native-acquisition/1").put("profile", "E09")
            .put("job", approved.job).put("samples", bank.pages)
            .put("authority", JSONObject().put("partition", "construction").put("learningAllowed", true)
                .put("sealedTruth", false).put("originals", bank.roots)
                .put("maximumStorageBytes",approval.maximumStorageBytes))
            .put("proposal", JSONObject().put("architecture", architecture).put("acquisition", plan))
    }
}
