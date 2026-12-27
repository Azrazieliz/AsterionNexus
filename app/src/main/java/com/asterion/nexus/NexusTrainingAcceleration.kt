package com.asterion.nexus

import org.json.JSONObject

/** Ordinary training uses the signed native numerical policy, not the
 * opt-in exact matrix experiment. Older signed jobs preserve their device. */
internal object NexusTrainingAcceleration {
    const val FIELD = "trainingAcceleration"
    const val MODE = "asterion.heterogeneous-training/6"
    private const val V5_MODE = "asterion.heterogeneous-training/5"
    private const val V4_MODE = "asterion.heterogeneous-training/4"
    private const val V3_MODE = "asterion.heterogeneous-training/3"
    private const val PREVIOUS_MODE = "asterion.heterogeneous-training/2"
    private const val LEGACY_MODE = "asterion.heterogeneous-training/1"
    fun validate(authority: JSONObject) {
        if (authority.has(FIELD)) require(authority.get(FIELD) in setOf(MODE, V5_MODE, V4_MODE, V3_MODE, PREVIOUS_MODE, LEGACY_MODE) &&
            !authority.has(NexusMatrixDeviceCheck.FIELD))
    }
    fun bind(request: JSONObject) {
        val authority = request.getJSONObject("authority")
        validate(authority)
        if (!authority.has(FIELD)) return
        val plan = request.getJSONObject("proposal").getJSONObject("acquisition")
        require(plan.get("device") == "cpu" || plan.get("device") == "native")
        require(!plan.has("acceleration"))
        plan.put("device", "native")
    }
    fun check(request: JSONObject, receipt: JSONObject) {
        val authority = request.getJSONObject("authority")
        validate(authority)
        require(authority.opt(FIELD) == receipt.opt(FIELD))
        if (authority.has(FIELD)) {
            require(receipt.getJSONObject("checkpoint").getJSONObject("numericalPolicy")
                .getJSONObject("acceleration").getString("schema") == "asterion.acceleration-policy/1")
        }
    }
}
