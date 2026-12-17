package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Durable cursor for the whole-Library component ABI, not a scheduler or an
 * adapter from the sixteen-root initial-acquisition ABI. The cursor is useless
 * without an actual authenticated streamed optimizer and is never a substitute
 * for its checkpoint, approval, or prepared sample validation.
 */
internal object NexusWholeLibraryLearningFrontier {
    const val ABI = "asterion.library-component-acquisition/1"
    private const val CURRENT = "nexus.library-native-current/1"
    private const val PAGE = "nexus.library-native-page/1"
    const val MAX_PAGE = 16
    private const val MAX_SAFE = 9_007_199_254_740_991L
    private const val MIB = 1L shl 20
    private val p = NexusCorpusProtocol
    private val none = "0".repeat(64)

    private fun hash(value: String): String = value.also { require(p.sha.matches(it) && it != none) }
    private fun exact(value: JSONObject, vararg fields: String) {
        require(value.keys().asSequence().toSet() == fields.toSet())
    }

    /** Authoritative adapter constructs this from a live signed LibraryApproval
     * only, never from a preview, naked "read Library" grant, or app UI fields. */
    data class Scope(val approvalSha256: String, val manifestSha256: String, val profile: String,
                     val recipeSha256: String, val eligibleCount: Long, val maximumStorageBytes: Long,
                     val job: String, val ownerSha256: String, val hostSignerSha256: String) {
        init {
            hash(approvalSha256); hash(manifestSha256); hash(recipeSha256); hash(ownerSha256); hash(hostSignerSha256)
            require(ownerSha256 != hostSignerSha256)
            require(p.uuid.matches(job))
            require(profile == "E01" || profile == "E02")
            require(eligibleCount in 1..MAX_SAFE)
            NexusCreatorSpans.range(maximumStorageBytes)
        }
        val wire: JSONObject get() = JSONObject().put("schema", ABI).put("approvalSha256", approvalSha256)
            .put("manifestSha256", manifestSha256).put("profile", profile).put("recipeSha256", recipeSha256)
            .put("eligibleCount", eligibleCount).put("maximumStorageBytes", maximumStorageBytes)
            .put("job",job).put("ownerSha256",ownerSha256)
        val digest: String get() = p.digest(wire)
        val journalMetadataBytes: Long get() = minOf(8L*MIB,maximumStorageBytes/32)
    }

    /** One actual approved original and the prepared observation from its
     * verified native-resolution pixels. Original and observation digests are
     * intentionally not interchangeable. Receipt bytes are checked below. */
    data class Observation(val ordinal: Long, val locationId: Long, val originalSha256: String,
                           val sampleSha256: String, val sampleBytes: Int) {
        init {
            require(ordinal in 1..MAX_SAFE && locationId > 0L)
            require(sampleBytes in 1..NexusJournalWire.SAMPLE)
            hash(originalSha256); hash(sampleSha256)
        }
        fun wire(): JSONObject = JSONObject().put("ordinal", ordinal).put("location", locationId.toString())
            .put("originalSha256", originalSha256).put("sampleSha256", sampleSha256)
            .put("sampleBytes",sampleBytes)
    }

    class Page internal constructor(val scope: Scope, val previous: Checkpoint?, observations: List<Observation>) {
        val observations: List<Observation> = java.util.Collections.unmodifiableList(observations.toList())
        val first: Long
        val last: Long
        init {
            require(this.observations.size in 1..MAX_PAGE &&
                this.observations.distinctBy { it.originalSha256 }.size == this.observations.size &&
                this.observations.distinctBy { it.locationId }.size == this.observations.size)
            require(previous == null || previous.scopeSha256 == scope.digest &&
                previous.approvalSha256 == scope.approvalSha256 && !previous.complete)
            first = Math.addExact(previous?.lastOrdinal ?: 0L, 1L)
            last = Math.addExact(first, this.observations.lastIndex.toLong())
            require(last <= scope.eligibleCount &&
                this.observations.indices.all { this.observations[it].ordinal == Math.addExact(first,it.toLong()) })
        }
        val wire: JSONObject get() = JSONObject().put("schema", PAGE).put("scopeSha256", scope.digest)
            .put("priorReceiptSha256", previous?.receiptSha256 ?: none)
            .put("firstOrdinal", first).put("lastOrdinal", last)
            .put("observations", JSONArray(observations.map(Observation::wire)))
        val digest: String get() = p.digest(wire)
        val lineage: String get() = p.digest(JSONObject()
            .put("schema", "nexus.library-consumed-lineage/1").put("scopeSha256", scope.digest)
            .put("priorLineageSha256", previous?.lineageSha256 ?: none).put("pageSha256", digest))
    }

    class Checkpoint private constructor(val scopeSha256: String, val approvalSha256: String,
                                        val lastOrdinal: Long, val eligibleCount: Long,
                                        val optimizerStep: Long, val optimizerSha256: String,
                                        val lineageSha256: String, val receiptSha256: String,
                                        private val receiptBody: JSONObject) {
        val complete get() = lastOrdinal == eligibleCount
        fun receipt(): JSONObject = p.copy(receiptBody)
        companion object {
            internal fun reopen(scope: Scope, wire: JSONObject): Checkpoint {
                exact(wire, "schema", "scopeSha256", "approvalSha256", "manifestSha256", "profile",
                    "recipeSha256", "eligibleCount", "maximumStorageBytes", "firstOrdinal", "lastOrdinal",
                    "priorReceiptSha256", "pageSha256", "lineageSha256", "optimizerStep", "optimizerSha256",
                    "finiteOptimizerMovement", "acquisitionPerformed", "qualified", "activated",
                    "job", "ownerSha256", "hostSignerSha256", "checkpoint")
                require(wire.get("schema") == ABI && wire.get("scopeSha256") == scope.digest &&
                    wire.get("approvalSha256") == scope.approvalSha256 && wire.get("manifestSha256") == scope.manifestSha256 &&
                    wire.get("profile") == scope.profile && wire.get("recipeSha256") == scope.recipeSha256 &&
                    wire.get("ownerSha256") == scope.ownerSha256 && wire.get("job") == scope.job &&
                    wire.get("hostSignerSha256") == scope.hostSignerSha256 &&
                    p.integer(wire,"eligibleCount",1,MAX_SAFE) == scope.eligibleCount &&
                    p.integer(wire,"maximumStorageBytes",1,MAX_SAFE) == scope.maximumStorageBytes &&
                    wire.get("finiteOptimizerMovement") == true && wire.get("acquisitionPerformed") == true &&
                    wire.get("qualified") == false && wire.get("activated") == false)
                val first = p.integer(wire,"firstOrdinal",1,scope.eligibleCount)
                val last = p.integer(wire,"lastOrdinal",first,scope.eligibleCount)
                val step = p.integer(wire,"optimizerStep",1,scope.eligibleCount)
                val prior = wire.getString("priorReceiptSha256")
                require((last - first) < MAX_PAGE && step == last &&
                    (if (first == 1L) prior == none else hash(prior) != none))
                hash(wire.getString("pageSha256"))
                val bank = wire.getJSONObject("checkpoint")
                val optimizer = hash(wire.getString("optimizerSha256"))
                require(p.integer(bank,"step",1,scope.eligibleCount) == step && p.digest(bank) == optimizer &&
                    bank.getJSONObject("parameters").length() > 0)
                return Checkpoint(scope.digest, scope.approvalSha256, last, scope.eligibleCount,
                    step, optimizer, hash(wire.getString("lineageSha256")),
                    p.digest(wire), p.copy(wire))
            }
        }
    }

    /** A valid-looking JSON reply, fabricated digests or a finished preview
     * are not authorization. Journal callers run the native verifier before
     * this shape/sequence check and before any progress is published. */
    internal fun transition(page: Page, native: JSONObject): Checkpoint {
        val selected = Checkpoint.reopen(page.scope, native)
        require(native.getLong("firstOrdinal") == page.first && selected.lastOrdinal == page.last &&
            native.getString("priorReceiptSha256") == (page.previous?.receiptSha256 ?: none) &&
            native.getString("pageSha256") == page.digest && selected.lineageSha256 == page.lineage &&
            selected.optimizerStep == Math.addExact(page.previous?.optimizerStep ?: 0L,page.observations.size.toLong()) &&
            selected.optimizerSha256 != page.previous?.optimizerSha256)
        return selected
    }

    /**
     * Host journal after native support. The caller must pass the real stored
     * optimizer verifier, not just compare text. All functions use the same
     * profile lease as ordinary learning. A killed process may leave orphan
     * private spans, but the only exposed cursor is the signed atomic CURRENT.
     */
    internal class Journal(private val app: Context, private val scope: Scope,
                           private val stillActive: (CancellationSignal) -> Scope,
                           private val verifyNative: (JSONObject, CancellationSignal) -> Unit) {
        private fun current(create: Boolean): AtomicFile? {
            val root = File(app.noBackupFilesDir.canonicalFile,"nexus-whole-library-component-v1")
            val dir = File(root,scope.approvalSha256)
            require(root.canonicalFile == root && dir.canonicalFile == dir)
            if (!dir.exists()) {
                if (!create) return null
                check(dir.mkdirs() || dir.isDirectory)
            }
            require(dir.isDirectory)
            val file = File(dir,"current.json")
            for (f in listOf(file,File(file.path + ".bak"),File(file.path + ".new")))
                require(f.canonicalFile == f && (!f.exists() || f.isFile) &&
                    f.length() <= Math.addExact(scope.journalMetadataBytes,256L))
            return AtomicFile(file)
        }

        private fun verifyScope(signal: CancellationSignal) {
            signal.throwIfCanceled()
            require(stillActive(signal) == scope) { "The exact Library learning approval changed." }
            signal.throwIfCanceled()
        }

        private fun read(file: AtomicFile?, signal: CancellationSignal): Checkpoint? {
            val saved = file?.let(NexusPhoneReview::load) ?: return null
            exact(saved,"schema","scopeSha256","native")
            require(saved.get("schema") == CURRENT && saved.get("scopeSha256") == scope.digest)
            val native = saved.getJSONObject("native")
            val head = Checkpoint.reopen(scope,native)
            verifyNative(p.copy(native),signal)
            return head
        }

        internal fun status(signal: CancellationSignal): Checkpoint? =
            NexusIntegratedExecutables.learningLease(app,scope.profile) {
                verifyScope(signal)
                read(current(create = false),signal).also { verifyScope(signal) }
            }

        /**
         * prepare holds only the next page. It must recheck the selected
         * roster, materialize exact local bytes, and fail on loss of access.
         * operation runs the real native optimizer; the existing lesson
         * custody lock prevents simultaneous reserve admission or withdrawal
         * at commit. A caller never gets to supply the initial counter.
         */
        internal fun advance(signal: CancellationSignal,
                             prepare: (afterOrdinal: Long, limit: Int) -> List<Observation>,
                             authorizePage: (Page, CancellationSignal) -> Unit,
                             operation: (Page, CancellationSignal) -> JSONObject): Checkpoint =
            NexusIntegratedExecutables.learningLease(app,scope.profile) {
                NexusPhoneBudget.exclusive(app,signal) {
                    verifyScope(signal)
                    val prior = read(current(create = false),signal)
                    if (prior?.complete == true) return@exclusive prior
                    val cursor = prior?.lastOrdinal ?: 0L
                    val limit = minOf(MAX_PAGE.toLong(), scope.eligibleCount - cursor).toInt()
                    val observations = prepare(cursor,limit)
                    require(observations.size in 1..limit)
                    val page = Page(scope,prior,observations)
                    NexusLessonCustody.enroll(app,signal) {
                        verifyScope(signal)
                        authorizePage(page,signal)
                        val native = operation(page,signal)
                        signal.throwIfCanceled()
                        val checked = transition(page,native)
                        verifyNative(checked.receipt(),signal)
                        val saved = JSONObject().put("schema",CURRENT).put("scopeSha256",scope.digest)
                            .put("native",checked.receipt())
                        val location = checkNotNull(current(create = true))
                        val signedBytes = p.utf8(p.canonical(saved)).size.toLong()
                        require(signedBytes <= scope.journalMetadataBytes &&
                            NexusPhoneBudget.spendable(checkNotNull(location.baseFile.parentFile)) >=
                            Math.addExact(Math.multiplyExact(signedBytes,2L),4096L))
                        verifyScope(signal)
                        authorizePage(page,signal)
                        signal.throwIfCanceled()
                        NexusPhoneReview.save(location,saved)
                        val reopened = checkNotNull(NexusPhoneReview.load(location))
                        require(p.same(saved,reopened))
                        checked
                    }
                }
            }
    }
}
