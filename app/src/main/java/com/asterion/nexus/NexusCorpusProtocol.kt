package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Transport shared with the actual Asterion consumer at f5a66222.
 * No generated intelligence, canonical identity allocator or media cache lives here. */
internal object NexusCorpusProtocol {
    const val CONTRACT = "asterion.nexus-corpus/1"
    const val PREFIX = "asterion.corpus.v1."
    const val MAX_REPLY = 512 * 1024
    const val MAX_PAGE = 256
    // Transitional read-only source label, never the final computational authority.
    const val AUTHORITY = "Nexus/Core/Fusion"
    const val MAX_SCOPE_AGE = 30L * 24 * 60 * 60 * 1000
    const val LEASE = 60L * 60 * 1000
    const val RETENTION = 7L * 24 * 60 * 60 * 1000
    val uuid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    val sha = Regex("^[0-9a-f]{64}$")
    class Denied(val code: String, val safeReason: String): Exception(safeReason)
    fun require(ok: Boolean, code: String, reason: String) {
        if (!ok) throw Denied(code, reason)
    }
    fun utf8(text: String) = text.toByteArray(StandardCharsets.UTF_8)
    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }
    fun digest(text: String) = hex(MessageDigest.getInstance("SHA-256").digest(utf8(text)))
    fun canonical(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") {
            JSONObject.quote(it) + ":" + canonical(value.get(it))
        }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
        is String -> JSONObject.quote(value)
        is Number -> JSONObject.numberToString(value)
        is Boolean -> value.toString()
        else -> throw Denied("SCHEMA", "Unsupported JSON value")
    }
    fun digest(value: JSONObject) = digest(canonical(value))
    fun copy(value: JSONObject) = JSONObject(value.toString())
    fun same(a: JSONObject,b: JSONObject) = canonical(a) == canonical(b)
    fun keys(value: JSONObject, allowed: Set<String>) {
        require(value.keys().asSequence().all { it in allowed }, "UNSUPPORTED", "Unsupported request field")
    }
    fun text(value: JSONObject, key: String, max: Int = 8192): String {
        val v = value.get(key)
        require(v is String && v.isNotBlank() && v.length <= max,"SCHEMA","Invalid " + key)
        return v as String
    }
    fun integer(value: JSONObject,key: String,min: Long,max: Long): Long {
        val v = value.get(key)
        require(v is Number,"SCHEMA","Invalid integer " + key)
        val n=(v as Number).toLong()
        require(v.toDouble()==n.toDouble() && n in min..max,"SCHEMA","Invalid integer extent")
        return n
    }
    fun purposes(values: JSONArray): List<String> {
        require(values.length() in 1..16,"PERMISSION","Explicit purposes required")
        val list=(0 until values.length()).map {
            val value=values.get(it)
            require(value is String && value.matches(Regex("^[a-z][a-z0-9_.-]{0,79}$")),"SCHEMA","Invalid acquisition purpose")
            value as String
        }
        require(list.distinct().size==list.size,"SCHEMA","Duplicate purpose")
        return list
    }
    fun root(value: String): String {
        require(value.startsWith("/") && value.length in 2..4096 && !value.endsWith("/") &&
            value.split('/').drop(1).all { it.isNotBlank() && it!="." && it!=".." } &&
            value.none { it.isISOControl() || it=='\\' },"PERMISSION","Select one explicit non-root cloud folder")
        return value
    }
    fun inside(root: String,path: String) = path == root || (if(root=="/")path.startsWith("/") else path.startsWith(root + "/"))
    fun signature(secret: String, payload: String): String {
        val mac=Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(utf8(secret),"HmacSHA256"))
        return hex(mac.doFinal(utf8(payload)))
    }
    fun equalSecret(a: String,b: String) = MessageDigest.isEqual(utf8(a),utf8(b))
    fun cursor(pin: JSONObject,secret: String,kind: String,ordinal: Long): String {
        val payload=pin.getString("id") + ":" + pin.getString("queryDigest") + ":" + kind + ":" + ordinal
        return ordinal.toString() + "." + signature(secret,payload)
    }
    fun ordinal(pin: JSONObject,secret: String,kind: String,raw: Any?): Long {
        if(raw==null || raw==JSONObject.NULL)return 0
        require(raw is String,"CURSOR","Invalid cursor")
        val s=raw as String
        require(s.matches(Regex("^[0-9]{1,18}\\.[0-9a-f]{64}$")),"CURSOR","Invalid cursor")
        val value=s.substringBefore('.').toLongOrNull() ?: throw Denied("CURSOR","Invalid cursor")
        require(equalSecret(s,cursor(pin,secret,kind,value)),"CURSOR","Cursor does not belong to this snapshot")
        return value
    }
}
