package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/**
 * The direct author is independent of E09. A retained signed E09 is a
 * different, explicitly selected action: its own grant fixes every source,
 * partition and target. Never reinterpret draft evidence as native authority.
 */
internal object NexusCreatorCore {
    private val p = NexusCorpusProtocol
    private val jobs = NexusNativeAcquisitionJobs
    private val active = setOf("queued", "running", "waiting")
    private fun result(state: String, message: String) = JSONObject().put("state", state).put("message", message)

    fun motion(c: Context, id: String, draftDigest: String? = null): JSONObject? {
        val drafts = NexusCreatorDrafts(c, id)
        return drafts.exclusive { drafts.motion(draftDigest) }
    }

    fun editMotion(c: Context, id: String, basisDigest: String, frame: Int, shoulder: Double, elbow: Double): JSONObject {
        val drafts = NexusCreatorDrafts(c, id)
        return drafts.exclusive { drafts.edit(basisDigest, frame, shoulder, elbow) }
    }

    fun run(c: Context, id: String, profile: String, objective: String, sources: List<Uri>,
            signal: CancellationSignal, setupId: String?, progress: (String) -> Unit): JSONObject {
        require(profile in NexusFirstPlan.profiles && p.uuid.matches(id))
        if (setupId == null) {
            require(objective.length in 2..2000 && objective == objective.trim())
            require(sources.size in 1..16 && sources.distinct().size == sources.size)
            require(sources.all { it.scheme == "content" && !it.authority.isNullOrBlank() })
            require(profile != "K06" || sources.size == 1)
        } else {
            require(p.sha.matches(setupId) && objective.length in 1..8192 && sources.isEmpty())
        }
        signal.throwIfCanceled()
        val binding = p.digest(JSONObject().put("request", id).put("profile", profile)
            .put("objective", objective).put("setup", setupId ?: JSONObject.NULL)
            .put("originals", JSONArray(sources.map { p.digest(it.toString()) })))
        val drafts = NexusCreatorDrafts(c, id)
        return drafts.exclusive {
            val work = drafts.open(binding)
            if (setupId == null) {
                direct(c, drafts, work, profile, sources, signal, progress)
            } else {
                retained(c, profile, objective, setupId, signal, progress)
            }
        }
    }

    private fun direct(c: Context, drafts: NexusCreatorDrafts, work: JSONObject, profile: String,
                       sources: List<Uri>, signal: CancellationSignal, progress: (String) -> Unit): JSONObject {
        var remaining = NexusCreatorEvidence.TOTAL
        var motion: ByteArray? = null
        for ((i, uri) in sources.withIndex()) {
            progress("Checking original " + (i + 1) + "/" + sources.size)
            val read = try {
                NexusCreatorEvidence.read(c, uri, signal, profile == "K06", remaining)
            } catch (e: OperationCanceledException) {
                throw e
            } catch (e: SecurityException) {
                throw e
            } catch (_: Exception) {
                signal.throwIfCanceled()
                return result("blocked", "Could not read the complete original " + (i + 1) +
                    ". Check local access and size (512 MiB total, 16 MiB for motion). No source was substituted.")
            }
            signal.throwIfCanceled()
            try { drafts.pin(work, i, read.evidence) } catch (_: IllegalArgumentException) {
                return result("blocked", "Original " + (i + 1) +
                    " changed or duplicates another selection. Restore the exact input or start a separate request.")
            }
            remaining -= read.evidence.getLong("length")
            motion = read.motion
        }
        if (profile == "K06") {
            val curve = drafts.motion() ?: run {
                val built = try {
                    NexusCreatorMotion.author(checkNotNull(motion), NexusCreatorEvidence::frame,
                        signal::throwIfCanceled, progress)
                } catch (e: OperationCanceledException) {
                    throw e
                } catch (_: Exception) {
                    signal.throwIfCanceled()
                    return result("blocked", "This motion pass needs a valid calibrated, two-hinge ZIP with " +
                        "its rig, orthographic camera, RGB frames, exact clock and SHA-256 manifest. No controls were inferred.")
                }
                signal.throwIfCanceled()
                drafts.initial(work, built)
            }
            val frames = curve.getJSONArray("controlsRadians").length()
            return result("prepared", "Saved motion draft " + curve.getInt("edition") + ": " +
                frames + " frames, " + (frames * 2) + " editable joint controls. " +
                "This is not a signed K06 file or D23 result. The independent Knowledge lowering and resolver are not yet connected.")
        }
        val rows = work.getJSONArray("sources")
        val measured = (0 until rows.length()).count { rows.getJSONObject(it).has("measurement") }
        val gap = when (profile) {
            "K07" -> "Canonical taxonomy construction still needs an independent authority and verified assignment path."
            "E09" -> "Creator genesis still needs the owned acquisition path and independently verified K06/D23 chronology."
            in setOf("K01", "K02", "K03", "K04", "K05") ->
                "The direct " + profile + " construction and independent Knowledge resolver are not yet connected."
            else -> "Direct " + profile + " acquisition and learned-closure construction are not yet connected."
        }
        return result("blocked", "Pinned " + rows.length() + " selected originals and measured " + measured +
            ". " + gap + " No signed file was created.")
    }

    /** Pin the full selection including generation and private references,
     * but expose neither grant plaintext nor key URIs to the setup selector. */
    internal fun selectionId(row: JSONObject): String {
        val fields = listOf("id", "family", "generation", "kind", "mode", "job", "namespace", "revision",
            "workingName", "workingSourcePin", "grantUri", "grantPin", "keyUri", "dependencies",
            "creatorGrantUri", "creatorGrantPin", "creatorKeyUri", "reviewerUri", "targetDerivative", "targetNamespace")
        return p.digest(JSONObject().apply { fields.forEach { put(it, row.opt(it) ?: JSONObject.NULL) } })
    }

    private fun records(c: Context): List<JSONObject> {
        val rows = jobs.records(c)
        val busy = rows.filter { it.optString("state") in active }.map { it.optString("family") }.toSet()
        return NexusNativeAcquisitionSetups.distinct(rows).filter {
            it.optString("kind") == "creator" && it.optString("family") !in busy &&
                it.optString("state") in setOf("boundary", "blocked", "paused") &&
                it.optString("mode") in setOf("advance", "start")
        }
    }

    /** Must be called off the UI thread. A broken or expired setup must not
     * hide a different usable one or disable independent authoring. */
    fun setups(c: Context): List<JSONObject> = records(c).mapNotNull { row ->
        try {
            val opening = jobs.opening(c, row, CancellationSignal())
            val target = checkNotNull(opening.creator).grant
            val g = opening.grant
            require(target.profile in NexusFirstPlan.profiles && target.profile != "K07")
            val identity = p.text(g.request, "identity", 8192)
            JSONObject().put("id", selectionId(row)).put("jobId", row.getString("id"))
                .put("identity", identity).put("profile", target.profile)
                .put("namespace", g.namespace).put("revision", g.revision)
                .put("targetNamespace", target.namespace).put("targetJob", target.job)
        } catch (_: Exception) { null }
    }

    private fun retained(c: Context, profile: String, objective: String, id: String,
                         signal: CancellationSignal, progress: (String) -> Unit): JSONObject {
        val row = records(c).singleOrNull { selectionId(it) == id }
            ?: return result("blocked", "The selected Creator setup is no longer available or is already active. Check Acquisition.")
        val opening = jobs.opening(c, row, signal)
        val selected = checkNotNull(opening.creator)
        val g = opening.grant
        require(selected.grant.profile == profile && profile != "K07" && objective == g.request.getString("identity"))
        val deadline = SystemClock.elapsedRealtime() + 180_000L
        fun invoke(creator: Boolean, op: String): JSONObject {
            signal.throwIfCanceled()
            check(records(c).any { selectionId(it) == id }) { "The native setup changed or was superseded" }
            require(op in setOf("inspect", "start", "advance"))
            val current = jobs.opening(c, row, signal)
            check(current.file == opening.file && current.dependencies == opening.dependencies &&
                current.key == opening.key && current.creator?.grant?.job == selected.grant.job)
            return if (creator) NexusNativeAcquisition.creatorOperation(c, current.file, current.grant,
                current.key, current.dependencies, checkNotNull(current.creator), op, signal)
            else NexusNativeAcquisition.operation(c, current.file, current.grant, current.key, current.dependencies, op, signal)
        }
        fun advance(creator: Boolean): NexusNativeContinuation.Outcome = NexusNativeContinuation.run(
            creator, false, { SystemClock.elapsedRealtime() < deadline }, { op -> invoke(creator, op) }
        ) { receipt ->
            val owner = if (creator) "Creator" else "Acquisition"
            progress(owner + " · " + receipt.optString("phase", "indexing") +
                if (receipt.has("sequence")) " · step " + receipt.getLong("sequence") else "")
            true
        }
        val history = NexusAcquisitionReceipts.retained(c, opening.file, g, opening.dependencies)
        if (history?.optBoolean("exactNativeStartConfirmed") != true) {
            progress("Confirming the exact signed acquisition request")
            invoke(false, "start")
        }
        val source = advance(false)
        if (source.end != NexusNativeContinuation.End.BOUNDARY)
            return result("prepared", "Acquisition checkpoint retained. Resume to inspect the signed journal and continue.")
        if (source.receipt.optString("phase") != "complete" || !source.receipt.optBoolean("candidateReady"))
            return result("blocked", "Acquisition stopped at " + source.receipt.optString("phase") + ". Check the signed job in Acquisition.")
        val prior = NexusNativeCreator.retained(c, g, selected.grant, opening.dependencies)
        if (prior == null || prior.optString("pending") == "start") {
            progress("Starting the exact Creator target")
            invoke(true, "start")
        }
        val outcome = advance(true)
        if (outcome.end != NexusNativeContinuation.End.BOUNDARY)
            return result("prepared", "Creator retained a signed checkpoint. Resume to inspect the same target and continue.")
        val live = outcome.receipt
        if (live.getString("phase") in setOf("publication", "complete"))
            NexusNativeCreator.checkReview(live, selected.grant)
        return conclusion(live, selected.grant.namespace, selected.grant.profile)
    }

    /** Called only after actual native inspection and independent review.
     * A pending publication never grants this action permission to publish. */
    internal fun conclusion(r: JSONObject, namespace: String, profile: String): JSONObject {
        require(r.get("nativeAuthority") == true && r.getString("protocol") == "asterion.native-creator/1" &&
            r.getString("derivative") == profile && r.get("protectedTruthExposed") == false)
        val phase = r.getString("phase")
        if (phase !in setOf("publication", "complete"))
            return result("blocked", "Creator stopped at " + phase + ". Inspect the signed checkpoint in Acquisition.")
        require(r.getString("namespace") == namespace)
        val review = r.getJSONObject("verification")
        val revision = r.getString("revision")
        val sha = review.getString("candidateSha256")
        require(p.sha.matches(sha) && p.sha.matches(revision) && review.get("independent") == true &&
            review.get("actualExecution") == true && review.getString("candidateRevision") == revision)
        val response = if (phase == "publication") {
            require(r.get("published") == false)
            result("review", "Independent review passed for this candidate. Confirm publication separately in Acquisition.")
        } else {
            require(r.get("published") == true && r.get("publicationReadbackVerified") == true &&
                r.getString("publishedSha256") == sha && r.getLong("publishedBytes") > 0)
            result("completed", "Reopened and verified the published " + profile + " revision.")
        }
        return response.put("revision", revision).put("sha256", sha)
    }
}
