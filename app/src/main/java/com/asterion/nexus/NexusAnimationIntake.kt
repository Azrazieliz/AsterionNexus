package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Full E04 digital clip projection, not K06 and not physical capture.
 * No generated supervision, inferred labels, frame interpolation or crop. */
internal object NexusAnimationIntake {
    const val ASSET = "asterion/animation-graphs-v1.json"
    const val TEMPLATE = "bc86f8019f246a3c2daf622035621b2be0b028718ee415843303e0aac1192295"
    private val s = NexusSpatialIntake
    private const val W = NexusSpatialIntake.SIZE
    private const val T = NexusSpatialIntake.FRAMES
    private const val N = NexusSpatialIntake.NODES

    private fun requirePort(group: JSONObject, name: String, vararg shape: Int) {
        val port = group.getJSONObject(name)
        s.exact(port,"shape","dtype","values")
        val dims = port.getJSONArray("shape")
        require(dims.length() == shape.size && shape.indices.all { dims.get(it) == shape[it] })
        val labels = name == "labels"
        require(port.get("dtype") == if (labels) "int32" else "f32le")
        val values = port.getJSONArray("values")
        require(values.length() == shape.fold(1,Int::times))
        var seen = false
        for (i in 0 until values.length()) {
            val value = values.get(i) as Number
            val v = value.toDouble()
            require(v.isFinite() && v.toFloat().isFinite())
            when (name) {
                "labels" -> require(value is Int && value in 0 until 264)
                "valid","editable_valid" -> require(v == 0.0 || v == 1.0)
                "adjacency","editable" -> require(v in 0.0..1.0)
            }
            if (v != 0.0) seen = true
        }
        if (name == "valid" || name == "editable_valid" || name == "labels") require(seen)
    }

    fun project(input: Map<String,ByteArray>, assets: JSONObject, limits: String, stages: JSONArray,
                check: () -> Unit): JSONArray {
        val raw = input.getValue("clip")
        val study = input.getValue("annotations")
        val notes = s.document(study)
        s.exact(notes,"schema","clipSha256","durations","plays","instruction","plans","construction","correction")
        val clip = s.hash(raw)
        require(notes.get("schema") == "asterion.digital-animation-study/1" && notes.get("clipSha256") == clip)
        val brief = notes.get("instruction") as String
        val plans = notes.getJSONObject("plans")
        s.exact(plans,"spatial-motion","spatial-construction","artwork-correspondence")
        val typed = notes.getJSONObject("construction")
        s.exact(typed,"labels","fields","adjacency","valid")
        requirePort(typed,"labels",1,N,s.LABEL)
        requirePort(typed,"fields",1,N,16)
        requirePort(typed,"adjacency",1,N,N)
        requirePort(typed,"valid",1,N)
        val edits = notes.getJSONObject("correction")
        s.exact(edits,"editable","editable_valid")
        requirePort(edits,"editable",1,1,W,W)
        requirePort(edits,"editable_valid",1,1,W,W)
        val media = NexusSpatialCodec.read(raw,notes,check)
        val initial = s.tensor(listOf(1,4,W,W),List(4*W*W) { media[it/(W*W)*T*W*W + it%(W*W)] })
        val latent = NexusSpatialCodec.encode(media,true,check)
        val originals = listOf(clip,s.hash(study))
        val selected = JSONObject().put("annotations",s.text(study)).put("apng",s.hex(raw))
        assets.put("initialAnimation",JSONObject().put("studies",JSONArray().put(selected))
            .put("declaredBoundaries",JSONArray(listOf(limits))))
        val pages = JSONArray()
        require(stages.length() == 7)
        for (i in 0 until stages.length()) {
            check()
            val role = stages.getJSONObject(i).getString("entry")
            val fields = JSONObject()
            val codec = role == "temporal-codec"
            if (!codec) s.teach(fields,brief,if (plans.has(role)) plans.get(role) as String else null)
            if (role == "spatial-motion" || role == "native-conditioning")
                typed.keys().forEach { fields.put(it,typed.get(it)) }
            when (role) {
                "temporal-codec" -> fields.put("media",s.tensor(listOf(1,4,T,W,W),media.toList()))
                "temporal-flow","native-conditioning" -> {
                    if (role == "native-conditioning") fields.put("image",initial)
                    NexusSpatialCodec.flow(fields,latent,clip,role)
                }
                "artwork-correspondence" -> fields.put("media",initial)
                "edit-localization" -> {
                    fields.put("image",initial)
                    edits.keys().forEach { fields.put(it,edits.get(it)) }
                }
                "spatial-motion","spatial-construction" -> Unit
                else -> error("Unrecognized Animation graph")
            }
            pages.put(JSONObject().put("stage","stage-$i").put("fields",fields)
                .put("evidence",JSONArray(if (codec) originals.take(1) else originals)))
        }
        return pages
    }
}
