package com.asterion.nexus

import com.asterion.nexus.NexusGenesisJobs.Candidate
import com.asterion.nexus.NexusGenesisJobs.Permit
import com.asterion.nexus.NexusGenesisJobs.Review
import org.json.JSONObject
import java.util.UUID

/** A list row is never approval or native evidence. Check each transition
 * against the exact selection the owner saw. The native job independently
 * reopens the signed roster, stored acquisition and immutable plan. */
internal object NexusFirstGenesis {
    private val p = NexusCorpusProtocol
    private fun digest(value: String) = p.sha.matches(value) && value.any { it != '0' }
    private fun identity(value: String) = p.uuid.matches(value) && UUID.fromString(value).run {
        version() == 4 && variant() == 2 && toString() == value
    }
    fun predecessors(profile: String): List<String> {
        require(profile in NexusExecutableStream.roles)
        return NexusFirstPlan.profiles.takeWhile { it != profile }
    }

    /** Index hints for the operator, not the signature check. Do not select
     * an arbitrary predecessor even when just one receipt is visible. */
    fun missing(profile: String, rows: List<JSONObject>): List<String> {
        val indexed = rows.filter { !it.optBoolean("incomplete") && it.opt("published") == false &&
            it.opt("qualityAccepted") == false && it.opt("schema") == "nexus.first-file-receipt/1" &&
            identity(it.optString("namespace")) && it.opt("key") == p.digest(it.getString("namespace")) &&
            digest(it.optString("revision")) && digest(it.optString("sha256")) }.map { it.optString("profile") }
        return predecessors(profile).filterNot { it in indexed }
    }

    fun choices(profile: String, candidates: List<Candidate>): List<Candidate> {
        require(profile in NexusExecutableStream.roles && candidates.all {
            it.profile == profile && identity(it.job) && digest(it.requestSha256) &&
                digest(it.checkpointSha256) && it.step > 0
        } && candidates.distinctBy { it.job }.size == candidates.size)
        return candidates
    }

    fun permit(selection: Candidate, operator: String, value: Permit): Permit {
        choices(selection.profile, listOf(selection))
        require(identity(value.namespace) && digest(operator) && value.operatorSpkiPin == operator &&
            digest(value.grantSha256) && value.maximumBytes > 0 && value.maximumSourceBytes > 0 &&
            value.maximumPriorBytes > 0 && value.epoch >= 0 && digest(value.predecessor) &&
            digest(value.packagePublicKey) && value.heldOutCount >= 0)
        require(if (selection.profile == "E09") value.preCreatorDigest?.let(::digest) == true
            else value.preCreatorDigest == null)
        return value
    }

    enum class Stage(val id: String, val title: String, val needsSigner: Boolean) {
        CREATE("new", "Create private first edition", true),
        RESUME("resume", "Resume exact construction", true),
        RECOVER("recover", "Recover the receipt", false),
        REOPEN("reopen", "Reopen signed edition", false);
        companion object { fun read(id: String) = entries.single { it.id == id } }
    }

    fun review(selection: Candidate, grant: Permit, value: Review): Review {
        permit(selection, value.operatorSpkiPin, grant)
        require(value.candidate == selection && value.namespace == grant.namespace &&
            value.grantSha256 == grant.grantSha256 && value.preCreatorDigest == grant.preCreatorDigest &&
            value.sourceBytes in 1..grant.maximumSourceBytes && value.maximumBytes == grant.maximumBytes &&
            value.components.isNotEmpty() && value.components.distinct() == value.components &&
            value.components.all { it.isNotBlank() && it.length <= 256 && it.none(Char::isISOControl) } &&
            value.parameterCount > 0 && value.signerSha256 != value.operatorSpkiPin &&
            listOf(value.modelRevision, value.selectorDigest,
                value.lineageSha256, value.planSha256, value.signerSha256, value.genesisSha256).all(::digest))
        Stage.read(value.stage)
        return value
    }

    /** Construction is followed by a fresh, physical native read in the
     * job. Never substitute a later namespace occupant on shelf return. */
    fun arrival(value: Review, grant: Permit, row: JSONObject): NexusPrivateReviewSource.Binding {
        review(value.candidate, grant, value)
        val binding = row.getJSONObject("binding")
        val previous = NexusFirstOrder.previous(value.candidate.profile, binding.optJSONObject("previous"))
        val trust = row.getJSONObject("trust")
        val scopes = trust.getJSONObject("trustedKeys")
        val keys = scopes.getJSONArray(value.namespace)
        require(scopes.length() == 1 && binding.get("publicTrustSha256") == p.digest(trust) &&
            keys.length() == 1 && keys.getString(0).equals(grant.packagePublicKey, ignoreCase = true) &&
            p.integer(binding, "epoch", 0, Long.MAX_VALUE) == grant.epoch)
        require(previous != null && previous.get("revision") == grant.predecessor &&
            binding.get("genesisSha256") == value.genesisSha256 && row.get("schema") == "nexus.first-file-receipt/1" &&
            row.get("profile") == value.candidate.profile && row.get("namespace") == value.namespace &&
            row.get("published") == false && row.get("qualityAccepted") == false &&
            p.integer(row,"bytes",200,value.maximumBytes) > 0 && p.integer(row,"operations",1,Int.MAX_VALUE.toLong()) > 0 &&
            listOf("revision", "sha256", "closureDigest", "manifestChunk").all { digest(row.getString(it)) } &&
            binding.get("planSha256") == value.planSha256 && binding.get("operatorSpkiPin") == value.operatorSpkiPin &&
            p.integer(binding, "sourceBytes", 1, grant.maximumSourceBytes) == value.sourceBytes)
        if (value.candidate.profile == "E09") {
            require(digest(checkNotNull(value.preCreatorDigest)) &&
                binding.get("seedObservationSha256") == value.preCreatorDigest)
            NexusFirstOrder.reverify(row)
        }
        return NexusFirstFiles.binding(row).also(NexusPrivateReviewSource::validate)
    }
}
