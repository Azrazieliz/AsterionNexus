package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec

/** Public transport only. A key carried by a document is never a trust
 * anchor. Verify the independently supplied fingerprint before using it. */
internal object NexusFirstSoundDecision {
    private const val LIMIT = 600 * 1024
    private val p = NexusCorpusProtocol
    data class Selection(val uri: Uri, val fingerprint: String, val fileSha: String, val signedSha: String)
    data class Checked(val selection: Selection, val approval: NexusGenesisSoundPermit.Approval)

    private fun hex(raw: String): ByteArray {
        require(raw.length % 2 == 0 && raw.all { it in "0123456789abcdef" })
        return ByteArray(raw.length / 2) { raw.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }

    internal fun approval(text: String, fingerprint: String): NexusGenesisSoundPermit.Approval {
        NexusGenesisInput.hash(fingerprint)
        // The only permitted nested content is the bounded signed document
        // encoded as text. Bound nesting before recursive parsers run.
        require(text.length in 1..LIMIT && text.count { it == '{' } <= 14 && text.count { it == '[' } <= 4)
        require(Json.parseToJsonElement(text).toString() == text)
        val q = JSONObject(text)
        require(q.keys().asSequence().toSet() == setOf("signed", "ownerSpkiHex", "signatureDerHex"))
        val key = q.get("ownerSpkiHex") as String
        val signature = q.get("signatureDerHex") as String
        val raw = q.get("signed") as String
        require(key.length == 182 && key.startsWith("3059301306072a8648ce3d020106082a8648ce3d03010703420004"))
        require(signature.length in 16..144 && raw.length in 1..NexusGenesisPair.MAX_LOWERING)
        val encoded = hex(key)
        require(NexusGenesisInput.sha(encoded) == fingerprint)
        val owner = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))
        require(owner.encoded.contentEquals(encoded) && NexusFirstPlan.verify(key, signature, raw) == fingerprint)
        return NexusGenesisSoundPermit.Approval(p.utf8(raw), hex(signature), p.digest(raw), owner)
    }

    fun read(c: Context, uri: Uri, fingerprint: String, signal: CancellationSignal, expected: Selection? = null): Checked {
        signal.throwIfCanceled()
        require(NexusCreatorWriting.local(c, uri))
        val text = NexusNativeMigration.readText(c, uri, signal, LIMIT)
        val approval = approval(text, fingerprint)
        val selection = Selection(uri, fingerprint, p.digest(text), approval.approvedSha256)
        require(expected == null || selection == expected)
        signal.throwIfCanceled()
        return Checked(selection, approval)
    }

    fun prepare(signed: NexusGenesisJobs.SignedPairReview, preview: NexusGenesisSound.Summary,
                approval: NexusGenesisSoundPermit.Approval, now: Long): NexusGenesisSoundPermit {
        require(signed.sha256 == preview.scopeSha256 && preview.chunks > 0)
        val raw = NexusGenesisInput.exact(signed.bytes(), NexusGenesisPair.MAX_LOWERING)
        val pair = NexusGenesisPair.parseLowering(raw, signed.sha256, now)
        return NexusGenesisSoundPermit.approve(pair, approval, now).also {
            require(it.planSha256 == preview.planSha256 && preview.sourceBytes in 1..it.maximumSourceBytes)
        }
    }

    fun verify(saved: NexusGenesisJobs.PreparedSound, preview: NexusGenesisSound.Summary, permit: NexusGenesisSoundPermit) {
        require(saved.namespace == permit.policy.namespace && saved.approvalSha256 == permit.approvalSha256 &&
            saved.scopeSha256 == preview.scopeSha256 && saved.planSha256 == preview.planSha256 &&
            saved.sourceBytes == preview.sourceBytes && saved.chunks == preview.chunks &&
            saved.lineageSha256 == NexusGenesisInput.sha(permit.lineage()))
        NexusGenesisInput.hash(saved.verificationSha256)
    }

    fun distinct(c: Context, vararg uris: Uri) {
        val ids = uris.map { uri ->
            require(NexusCreatorWriting.local(c, uri))
            NexusNativeOutputGrant.identity(c, uri)
        }
        require(ids.indices.none { i -> (0 until i).any { j -> NexusNativeOutputGrant.overlaps(ids[i], ids[j]) } })
    }

    /** A reviewed issuance is bound to the exact preparation and a separate
     * decision. Recovery only reads retained signed bytes, never a new key. */
    fun checkReview(prepared: NexusGenesisJobs.PreparedSound, owner: String, grant: String,
                    review: NexusGenesisJobs.SoundReview) {
        require(review.prepared == prepared && review.ownerSpkiPin == owner &&
            review.grantSha256 == grant && grant != prepared.approvalSha256 && review.maximumBytes >= 200)
        listOf(owner, grant, review.packagePublicKey, review.genesisSha256).forEach { NexusGenesisInput.hash(it) }
        require(review.stage in setOf("new", "recover", "reopen"))
    }

    fun arrival(review: NexusGenesisJobs.SoundReview, receipt: JSONObject) {
        val prepared = review.prepared
        val binding = receipt.getJSONObject("binding")
        val trust = receipt.getJSONObject("trust")
        val entries = trust.getJSONObject("trustedKeys")
        val keys = entries.getJSONArray(prepared.namespace)
        require(receipt.get("schema") == "nexus.first-file-receipt/1" && receipt.get("profile") == "E05" &&
            receipt.get("key") == p.digest(prepared.namespace) && receipt.get("namespace") == prepared.namespace &&
            receipt.get("published") == false && receipt.get("qualityAccepted") == false &&
            binding.get("planSha256") == prepared.planSha256 && binding.get("genesisSha256") == review.genesisSha256 &&
            binding.get("publicTrustSha256") == p.digest(trust) && entries.length() == 1 &&
            keys.length() == 1 && keys.get(0) == review.packagePublicKey)
        p.integer(binding, "sourceBytes", prepared.sourceBytes, prepared.sourceBytes)
        p.integer(receipt, "bytes", 200, review.maximumBytes)
        p.integer(receipt, "operations", 1, Int.MAX_VALUE.toLong())
        for (field in listOf("revision", "sha256", "closureDigest", "manifestChunk"))
            NexusGenesisInput.hash(receipt.get(field) as String)
    }
}
