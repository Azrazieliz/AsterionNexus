package com.asterion.nexus

import com.asterion.nexus.NexusVisualIntake.Original
import com.asterion.nexus.NexusVisualIntake.Profile
import com.asterion.nexus.NexusVisualIntake.Provenance
import com.asterion.nexus.NexusVisualIntake.Selection
import org.json.JSONObject
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec

/**
 * A roster provides commitments and the public key only. It cannot grant
 * itself authority: the independently entered pin must match, and learning
 * still requires a detached owner signature on the exact inspected scope.
 */
internal object NexusVisualRights {
    const val LIMIT = 256 * 1024
    private val p = NexusCorpusProtocol
    data class Source(val role: String, val reference: String, val raw: ByteArray)
    data class Open(val selection: Selection, val owner: ByteArray, val roster: String, val pin: NexusVisualIntake.Pin)
    fun hash(raw: ByteArray): String = p.hex(MessageDigest.getInstance("SHA-256").digest(raw))

    fun roles(profile: Profile, third: Boolean = false): List<String> {
        require(!third || profile == Profile.RADIOMETRIC)
        return listOf("source", "target", "annotation", profile.direct) +
            if (profile == Profile.IMAGE) emptyList() else listOf("radiometric-inverse", "fit-1") +
                if (third) listOf("fit-2") else emptyList()
    }

    private fun record(item: JSONObject, role: String? = null): Provenance {
        val fields = setOf("sha256", "source", "identity", "work", "lineage", "rightsReceipt")
        require(item.keys().asSequence().toSet() == if (role == null) fields else fields + "role")
        if (role != null) require(item.get("role") == role)
        val history = item.getJSONArray("lineage")
        require(history.length() <= 32)
        return Provenance(item.get("sha256") as String, item.get("source") as String, item.get("identity") as String,
            item.get("work") as String, List(history.length()) { history.get(it) as String }, item.get("rightsReceipt") as String)
    }

    fun open(profile: Profile, files: List<Source>, raw: ByteArray, trusted: String,
             maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES): Open {
        NexusCreatorSpans.range(maximumStorageBytes)
        require(raw.size in 1..LIMIT && files.map { it.role } == roles(profile, files.size == 7))
        val roster = NexusVisualIntake.document(raw)
        require(roster.keys().asSequence().toSet() == setOf("schema", "profile", "ownerSpkiHex", "notBeforeUtcMs",
            "expiresAtUtcMs", "boundaries", "selection", "heldOut"))
        require(roster.get("schema") == "nexus.visual-rights/1" && roster.get("profile") == profile.code)
        val key = roster.get("ownerSpkiHex") as String
        require(key.length == 182 && key.all { it in "0123456789abcdef" })
        val owner = ByteArray(91) { i -> key.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
        require(hash(owner) == trusted &&
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(owner)).encoded.contentEquals(owner))
        val entries = roster.getJSONArray("selection")
        val excluded = roster.getJSONArray("heldOut")
        require(entries.length() == files.size && excluded.length() in 1..64)
        val allowed = files.mapIndexed { i, file ->
            Original(file.role, file.reference, file.raw, record(entries.getJSONObject(i), file.role))
        }
        fun time(field: String): Long {
            val value = roster.get(field)
            require(value is Long || value is Int)
            return p.integer(roster, field, 1, 253402300799999L)
        }
        val selection = Selection(profile, allowed, List(excluded.length()) { record(excluded.getJSONObject(it)) },
            roster.get("boundaries") as String, time("notBeforeUtcMs"), time("expiresAtUtcMs"),maximumStorageBytes)
        return Open(selection, owner, hash(raw), NexusVisualIntake.inspect(selection, owner))
    }
}
