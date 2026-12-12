package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/**
 * Compact local comparison of one completed, authorized pack readback.
 * Not a signature, evaluation result, installation grant or export format.
 * The caller alone owns the read-only, signature-verified native sessions;
 * no file, journal or activity input can provide the observations.
 */
internal object NexusExecutableReadback {
    private val p = NexusCorpusProtocol

    fun digest(pack: String, manifest: String, grant: String, pins: List<JSONObject>,
               observations: List<NexusInitialRoutes.Executable>): String {
        val roles = NexusExecutableStream.roles
        require(listOf(pack, manifest, grant).all(p.sha::matches) &&
            pins.size == roles.size && observations.size == roles.size)
        val actual = JSONArray()
        for ((i, role) in roles.withIndex()) {
            val pin = pins[i]
            val observed = observations[i]
            require(pin.get("profile") == role && observed.pin == p.digest(pin) &&
                listOf(observed.model, observed.selector, observed.dispatch).all(p.sha::matches) &&
                observed.weighted in 1..observed.primary)
            actual.put(JSONObject().put("profile", role).put("pin", observed.pin)
                .put("model", observed.model).put("selector", observed.selector)
                .put("dispatch", observed.dispatch).put("primary", observed.primary)
                .put("weighted", observed.weighted))
        }
        return p.digest(JSONObject().put("pack", pack).put("manifest", manifest)
            .put("grant", grant).put("signedExecutableReadback", actual))
    }
}
