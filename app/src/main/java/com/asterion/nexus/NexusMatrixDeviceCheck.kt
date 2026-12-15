package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Optional inside a signed, private curriculum only. Normal requests retain
 * the exact CPU plan they already had; no setting is inferred from a parent,
 * imported edition, diagnostic, or a successful comparison in another job. */
internal object NexusMatrixDeviceCheck {
    const val FIELD = "matrixDeviceCheck"
    const val GPU = "vulkan-f32-exact-forward/1"
    const val BOTH = "htp-f16-vulkan-f32-exact-forward/1"
    private val p = NexusCorpusProtocol
    private val driverDigest = Regex("[0-9a-fA-F]{64}")

    fun mode(authority: JSONObject): String? {
        if (!authority.has(FIELD)) return null
        val selected = authority.get(FIELD)
        require(selected == GPU || selected == BOTH) { "Unknown matrix verification choice" }
        return selected as String
    }

    fun bindPlan(request: JSONObject, signed: JSONObject?) {
        val chosen = mode(request.getJSONObject("authority")) ?: return
        if (signed != null) {
            require(mode(signed.getJSONObject("authority")) == chosen)
            validatePlan(signed)
        }
        val plan = request.getJSONObject("proposal").getJSONObject("acquisition")
        require(plan.get("device") == "cpu" && !plan.has("acceleration"))
        plan.put("device","native")
    }

    fun validatePlan(request: JSONObject) {
        if (mode(request.getJSONObject("authority")) == null) return
        val plan = request.getJSONObject("proposal").getJSONObject("acquisition")
        require(plan.get("device") == "native" && !plan.has("acceleration"))
    }

    private fun policy(mode: String): JSONObject {
        val routes = JSONArray()
        if (mode == BOTH) routes.put(JSONObject().put("backend","qnn-htp").put("precision","float16"))
        routes.put(JSONObject().put("backend","vulkan").put("precision","float32"))
        val rule = JSONObject().put("verification","all-output-elements")
            .put("absoluteTolerance",0).put("relativeTolerance",0)
            .put("maximumDispatchNanoseconds",2_000_000_000L).put("required",false).put("routes",routes)
        val operations = JSONObject()
        for (op in listOf("linear","batch_matmul")) operations.put(op,JSONObject().put("forward",rule))
        return JSONObject().put("schema","asterion.acceleration-policy/1").put("operations",operations)
    }

    /** Accumulated during the existing signed predecessor walk, never by
     * copying checkpoint trees. Rebuilt from scratch after interruption. */
    class Ledger {
        private var slices = 0
        private var gpu = 0
        private var htp = 0
        private var rejected = 0
        private var unavailable = 0
        private var skipped = 0

        fun observe(request: JSONObject, receipt: JSONObject) {
            val choice = mode(request.getJSONObject("authority"))
            require(choice == mode(receipt))
            if (choice == null) return
            validatePlan(request)
            val numerical = receipt.getJSONObject("checkpoint").getJSONObject("numericalPolicy")
            require(numerical.get("reference") == "native-f32-edges-f64-adjoints-adamw-v1" &&
                p.same(numerical.getJSONObject("acceleration"),policy(choice)))
            val dispatch = receipt.getJSONObject("dispatch")
            require(dispatch.get("schema") == "asterion.actual-dispatch-receipt/1" &&
                dispatch.get("productionCompetenceEstablished") == false &&
                dispatch.get("qnnParameterAcquisition") == false && dispatch.get("qnnOptimizer") == false)
            val paths = dispatch.getJSONArray("paths")
            val seen = mutableSetOf<Pair<String,String>>()
            val accepted = mutableSetOf<String>()
            var g = 0; var h = 0; var r = 0; var u = 0
            for (i in 0 until paths.length()) {
                val row = paths.getJSONObject(i)
                val parts = row.getString("path").split('/',limit=6)
                require(parts.size == 5)
                val (operation,phase,backend,precision,status) = parts
                if (backend == "cpu-reference") continue
                require(operation in setOf("linear","batch_matmul") && phase == "forward")
                require((backend == "vulkan" && precision == "float32") ||
                    (backend == "qnn-htp" && precision == "float16" && choice == BOTH))
                require(seen.add(operation to backend) && status in setOf("0","1","2","3","5","6"))
                p.integer(row,"calls",1,1)
                p.integer(row,"qualifiedCallsWithoutRepeatedOracle",0,0)
                val failed = p.integer(row,"rejectedComparisons",0,if (status == "0") 1L else 0L)
                when {
                    status != "0" -> u++
                    failed > 0 -> r++
                    else -> {
                        require(accepted.add(operation))
                        p.integer(row,"submittedWork",1,Long.MAX_VALUE)
                        p.integer(row,"maximumAbsoluteError",0,0)
                        p.integer(row,"maximumRelativeError",0,0)
                        val actual = row.getJSONObject("actualDevice")
                        require(actual.get("backend") == backend && actual.get("precision") == precision)
                        p.integer(actual,"runtimeAbi",1,1)
                        require(driverDigest.matches(actual.getString("codeDigest")) &&
                            actual.getString("backendBuild").isNotEmpty() && actual.getString("hardwareIdentity").isNotEmpty())
                        if (backend == "vulkan") g++ else h++
                    }
                }
            }
            slices++; gpu += g; htp += h; rejected += r; unavailable += u
            if (seen.isEmpty()) skipped++
        }

        fun summary(): JSONObject? = if (slices == 0) null else JSONObject()
            .put("slices",slices).put("verifiedGpu",gpu).put("verifiedHtp",htp)
            .put("rejected",rejected).put("unavailable",unavailable).put("withoutDispatch",skipped)
            .put("qualification",false)
    }

    fun describe(summary: JSONObject): String {
        val gpu = summary.getInt("verifiedGpu")
        val htp = summary.getInt("verifiedHtp")
        val outcomes = if (gpu + htp == 0) "No device results used." else
            "Bit-exact forward results used: $gpu GPU, $htp NPU."
        return "Last learning job · ${summary.getInt("slices")} signed slices. $outcomes " +
            "${summary.getInt("rejected")} results rejected, ${summary.getInt("unavailable")} dispatches unavailable, " +
            "${summary.getInt("withoutDispatch")} slices without a device attempt. No speed or quality qualification."
    }
}
