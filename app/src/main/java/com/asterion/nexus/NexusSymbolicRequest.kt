package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/**
 * Initial V2 manifests only. JSONObject.numberToString silently changes a
 * symbolic 1000.0 into integer 1000. The independent graph verifier binds
 * those kinds separately. Keep sorted keys and preserve the original numeric
 * kind without touching sample bytes, grants, or older signed requests.
 */
internal object NexusSymbolicRequest {
    fun encode(staged: JSONObject): ByteArray {
        require(staged.getString("schema") == NexusCreatorSpans.SCHEMA)
        val rows = staged.getJSONArray("samples")
        require(rows.length() in 1..4096)
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            require(!row.has("fields") && NexusCorpusProtocol.sha.matches(row.getString("sampleSha256")))
        }
        val text = StringBuilder()
        fun emit(x: Any, depth: Int) {
            require(depth <= 128 && text.length <= (1 shl 20))
            when (x) {
                is JSONObject -> {
                    text.append('{')
                    for ((i, key) in x.keys().asSequence().toList().sorted().withIndex()) {
                        if (i != 0) text.append(',')
                        text.append(JSONObject.quote(key)).append(':')
                        emit(x.get(key), depth + 1)
                    }
                    text.append('}')
                }
                is JSONArray -> {
                    text.append('[')
                    for (i in 0 until x.length()) {
                        if (i != 0) text.append(',')
                        emit(x.get(i), depth + 1)
                    }
                    text.append(']')
                }
                is Number -> {
                    require(x.toDouble().isFinite() && (x is Long || x is Int || x is Double || x is Float ||
                        x is java.math.BigDecimal || x is java.math.BigInteger))
                    text.append(x.toString())
                }
                else -> text.append(NexusCorpusProtocol.canonical(x))
            }
        }
        emit(staged, 0)
        return NexusCorpusProtocol.utf8(text.toString()).also { require(it.size in 1..(1 shl 20)) }
    }
}
