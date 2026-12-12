package com.asterion.nexus

import org.json.JSONObject

/**
 * One structural learned-program check for both the ordinary private writer
 * and a local construction trace. No verdict, descriptor or writer capability
 * can be inferred from this check. Physical bytes need independent reopening.
 */
internal object NexusCreatorWeights {
    private val p = NexusCorpusProtocol
    fun check(code: JSONObject, trained: JSONObject, parameters: JSONObject,
              span: (JSONObject) -> JSONObject): Set<String> {
        val seen = mutableSetOf<String>()
        for (part in listOfNotNull(code,code.optJSONObject("forward"),code.optJSONObject("encoder"),code.optJSONObject("field"))) {
            val table = part.optJSONObject("parameters") ?: continue
            for (slot in table.keys()) {
                val used = table.getJSONObject(slot)
                val key = used.getString("owned_name")
                val owned = parameters.getJSONObject(key)
                require(key.isNotBlank() && listOf("dtype","shape","bytes","chunks","sha256").all {
                    p.canonical(used.get(it)) == p.canonical(owned.get(it))
                })
                val shape = used.getJSONArray("shape")
                var bytes = 4L
                for (i in 0 until shape.length()) {
                    val width = NexusNativeTaskOptions.positiveInteger(JSONObject().put("width",shape.get(i)),"width")
                    bytes = Math.multiplyExact(bytes,width)
                }
                require(used.getString("dtype") == "<f4" && bytes == NexusNativeTaskOptions.positiveInteger(used,"bytes") &&
                    p.sha.matches(used.getString("sha256")))
                val refs = used.getJSONArray("chunks")
                var count = 0L
                for (i in 0 until refs.length()) {
                    val ref = refs.getJSONObject(i)
                    val chunk = span(ref)
                    val n = NexusNativeTaskOptions.positiveInteger(chunk,"length")
                    require(NexusNativeTaskOptions.positiveInteger(ref,"kind") == 6L &&
                        NexusNativeTaskOptions.positiveInteger(chunk,"kind") == 6L &&
                        p.sha.matches(ref.getString("chunk")) && ref.getString("chunk") == chunk.getString("expectedDigest") &&
                        p.sha.matches(chunk.getString("expectedSha256")) && n == NexusNativeTaskOptions.positiveInteger(ref,"bytes"))
                    // A single span covers the complete tensor. Multiple
                    // spans require hashing the actual concatenated bytes,
                    // never a fabricated hash of their individual digests.
                    if (refs.length() == 1) require(chunk.getString("expectedSha256") == used.getString("sha256"))
                    count = Math.addExact(count,n)
                }
                val history = trained.getJSONObject(key)
                require(count == bytes && NexusNativeTaskOptions.positiveInteger(history,"updates") > 0 &&
                    history.getJSONArray("evidence").length() > 0 && history.getJSONArray("objectives").length() > 0)
                seen.add(key)
            }
        }
        require(seen == trained.keys().asSequence().toSet())
        return seen
    }
}
