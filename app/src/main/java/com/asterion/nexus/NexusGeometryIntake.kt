package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** One bounded measured surface window. The plans and joint names are
 * explicit owner supervision, never labels guessed from an OBJ or a camera. */
internal object NexusGeometryIntake {
    const val ASSET = "asterion/geometry-graphs-v1.json"
    const val TEMPLATE = "259889a99abf5bfe87221a18ea8534d2172d07717cfef6d942d661d3203b6eda"
    private const val V = 8
    private const val J = NexusSpatialIntake.NODES
    private const val T = NexusSpatialIntake.TOKENS
    private val s = NexusSpatialIntake

    private fun matrix(a: JSONArray, count: Int, width: Int): List<Float> {
        require(a.length() == count)
        return (0 until count).flatMap { i ->
            val row = a.getJSONArray(i)
            require(row.length() == width)
            (0 until width).map { (row.get(it) as Number).toFloat().also { n -> require(n.isFinite()) } }
        }
    }

    fun project(input: Map<String,ByteArray>, assets: JSONObject, limits: String, stages: JSONArray,
                check: () -> Unit): JSONArray {
        val mesh = input.getValue("mesh")
        val m = s.document(mesh)
        s.exact(m,"surface","triangles","parents")
        val surface = m.getJSONObject("surface")
        val sizes = linkedMapOf("coordinates" to (V to 3), "normals" to (V to 3), "uv" to (V to 2),
            "material" to (1 to 12), "skin_weights" to (V to J), "joint" to (J to 16))
        s.exact(surface,*sizes.keys.toTypedArray())
        val table = sizes.mapValues { (name,size) -> matrix(surface.getJSONArray(name),size.first,size.second) }
        val vertices = table.getValue("coordinates")
        val joint = table.getValue("joint")
        val skin = table.getValue("skin_weights")
        require(skin.all { it in 0f..1f } && skin.chunked(J).all { abs(it.sum()-1f) < .00001f })
        val faces = m.getJSONArray("triangles")
        require(faces.length() in 1..T)
        val corners = (0 until faces.length()).flatMap { i ->
            val row = faces.getJSONArray(i)
            require(row.length() == 3)
            val ids = (0..2).map { row.get(it) as Int }
            require(ids.distinct().size == 3 && ids.all { it in 0 until V })
            ids
        }
        val parents = m.getJSONArray("parents")
        require(parents.length() == J && parents.isNull(0))
        val parent = List(J) { i ->
            if (i == 0) -100 else (parents.get(i) as Int).also { require(it in 0 until i) }
        }
        val teaching = s.document(input.getValue("approval")).getJSONObject("teaching")
        s.exact(teaching,"instruction","plans","jointNames")
        val plans = teaching.getJSONObject("plans")
        s.exact(plans,"geometry","reference-reconstruction","native-surface","solid-depth-construction",
            "reference-correspondence","native-conditioning")
        val names = teaching.getJSONArray("jointNames")
        require(names.length() == J)
        val labels = (0 until J).flatMap { i ->
            val ids = s.codes(names.get(i) as String, s.LABEL)
            ids + List(s.LABEL - ids.size) { 0 }
        }
        val depth = input.getValue("depth")
        val doc = s.document(depth)
        require(doc.get("schema") == "asterion.depth-observations/1" &&
            doc.getJSONObject("independentPartition").get("role") == "fit" &&
            doc.get("height") == s.SIZE && doc.get("width") == s.SIZE)
        val texture = input.getValue("texture")
        val reference = input.getValue("reference")
        NexusSpatialCodec.read(reference, null, check)
        val latent = NexusSpatialCodec.encode(NexusSpatialCodec.read(texture,null,check),false,check)
        val meshId = s.hash(mesh)
        val texId = s.hash(texture)
        assets.put("initialGeometry",JSONObject().put("mesh",s.text(mesh))
            .put("declaredBoundaries",JSONArray(listOf(limits))))
        require(stages.length() == 8)
        val pages = JSONArray()
        for (i in 0 until stages.length()) {
            check()
            val role = stages.getJSONObject(i).getString("entry")
            val fields = JSONObject()
            val page = JSONObject().put("stage","stage-$i").put("fields",fields)
            val ids = mutableListOf(meshId)
            if (role != "surface-codec") s.teach(fields,teaching.get("instruction") as String,
                if (role == "surface-flow") null else plans.get(role) as String)
            if (role == "geometry" || role == "reference-reconstruction") {
                fields.put("vertices",s.tensor(listOf(1,V,3),vertices))
                fields.put("joints",s.tensor(listOf(1,J,3),joint.chunked(16).flatMap { it.take(3) }))
                for ((name,size) in sizes) {
                    val measured = table.getValue(name)
                    val width = size.second
                    val shape = listOf(1,T,width)
                    fields.put(name,s.tensor(shape,measured + List(T*width-measured.size) { 0f }))
                    fields.put(name+"_valid",s.tensor(shape,List(T*width) { if (it < measured.size) 1 else 0 }))
                }
                fields.put("vertex_target",s.tensor(listOf(1,T,3),corners + List(T*3-corners.size) { -100 }))
                fields.put("joint_parent_target",s.tensor(listOf(1,T),parent + List(T-J) { -100 }))
            }
            when (role) {
                "reference-reconstruction", "reference-correspondence", "surface-codec" -> {
                    val raw = if (role == "surface-codec") texture else reference
                    if (role == "surface-codec") ids.clear()
                    ids.add(0,s.hash(raw))
                    page.put("geometryOriginals",JSONArray().put(JSONObject().put("codec","png").put("bytes",s.hex(raw))))
                }
                "solid-depth-construction" -> {
                    ids.add(0,s.hash(depth))
                    page.put("geometryOriginals",JSONArray().put(s.text(depth)))
                }
                "surface-flow" -> {
                    ids.add(texId)
                    fields.put("material",s.tensor(listOf(1,1,12),table.getValue("material")))
                    NexusSpatialCodec.flow(fields,latent,texId,role)
                }
                "native-conditioning" -> {
                    fields.put("fields",s.tensor(listOf(1,J,16),joint))
                    fields.put("labels",s.tensor(listOf(1,J,s.LABEL),labels,true))
                    fields.put("valid",s.tensor(listOf(1,J),List(J) { 1 }))
                    fields.put("adjacency",s.tensor(listOf(1,J,J),List(J*J) {
                        val row = it / J
                        val col = it % J
                        when {
                            row == 0 && col == 0 -> 1f
                            row > 0 && (col == row || col == parent[row]) -> .5f
                            else -> 0f
                        }
                    }))
                }
                "geometry","native-surface" -> Unit
                else -> error("Unrecognized Geometry graph")
            }
            pages.put(page.put("evidence",JSONArray(ids)))
        }
        return pages
    }
}
