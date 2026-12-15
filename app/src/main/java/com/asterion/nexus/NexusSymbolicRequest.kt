package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter

/**
 * Initial V2 manifests and signed E04 teaching labels. JSONObject.numberToString silently changes a
 * symbolic 1000.0 into integer 1000. The independent graph verifier binds
 * those kinds separately. Keep sorted keys and preserve the original numeric
 * kind without rewriting grants, older signed requests, or legacy samples.
 */
internal object NexusSymbolicRequest {
    /** Preserve numeric kinds for an independently reconstructed graph. */
    fun value(value:JSONObject):ByteArray=exact(value,NexusJournalWire.request)
    fun encode(staged: JSONObject): ByteArray {
        require(staged.getString("schema") == NexusCreatorSpans.SCHEMA)
        val rows = staged.getJSONArray("samples")
        require(rows.length() in 1..4096)
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            require(!row.has("fields") && NexusCorpusProtocol.sha.matches(row.getString("sampleSha256")))
        }
        return exact(staged,NexusJournalWire.request)
    }

    /** Files compares E04 typed construction and correction records directly
     * to the untouched annotation document. Keep integral floats as floats
     * on those pages, both at staging and during independent resume replay. */
    fun sampleBytes(request: JSONObject, row: JSONObject): ByteArray {
        val fields = row.optJSONObject("fields")
        // Creator binds typed observations and the raw little-endian media
        // bytes. Neither integral floats nor signed zero may change on resume.
        if (request.opt("profile") == "E09" && fields != null &&
            request.optJSONObject("proposal")?.optJSONObject("architecture")?.optJSONObject("source")
                ?.optJSONObject("ownedAssets")?.optJSONObject("initialCreator") != null) return exact(row)
        if (request.opt("profile") == "E04" && fields != null &&
            (fields.has("adjacency") || fields.has("editable")) &&
            request.optJSONObject("proposal")?.optJSONObject("architecture")?.optJSONObject("source")
                ?.optJSONObject("ownedAssets")?.optJSONObject("initialAnimation") != null) {
            return exact(row)
        }
        return NexusCorpusProtocol.utf8(NexusCorpusProtocol.canonical(row))
    }

    fun signed(value:JSONObject)=exact(value,8 shl 20)
    private fun exact(staged: JSONObject,maximum:Int=1 shl 20): ByteArray {
        // Count actual UTF-8 before extending the buffer. Do not keep a
        // request-sized StringBuilder, String and encoded copy all at once.
        val encoded = object : ByteArrayOutputStream() {
            override fun write(value: Int) {
                require(size() < maximum)
                super.write(value)
            }
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                require(length in 0..(maximum - size()))
                super.write(bytes, offset, length)
            }
        }
        stream(staged,encoded)
        NexusJournalWire.admit(encoded.size(), maximum)
        return encoded.toByteArray()
    }

    /** Same exact UTF-8 and typed numbers for an already bounded sink.
     * The caller owns the destination, cancellation and durability. */
    internal fun stream(staged: JSONObject,output:java.io.OutputStream,meter:((Int,Int)->Unit)?=null) {
        val text = OutputStreamWriter(output, Charsets.UTF_8).buffered()
        fun emit(x: Any, depth: Int) {
            require(depth <= 128)
            meter?.invoke(depth,if(x is String)x.length else 0)
            when (x) {
                is JSONObject -> {
                    text.append('{')
                    for ((i, key) in x.keys().asSequence().toList().sorted().withIndex()) {
                        meter?.invoke(depth,key.length)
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
        emit(staged,0)
        text.flush()
    }
}
