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
    private const val PAGE_WITNESS = "nexus.library-native-page-witness/1"
    private const val PENDING = "nexus.library-native-pending/1"
    private const val RECORD_ALLOWANCE = 256L
    const val MAX_PAGE = 16
    private const val MAX_SAFE = 9_007_199_254_740_991L
    private const val MIB = 1L shl 20
    private val p = NexusCorpusProtocol
    private val none = "0".repeat(64)

    private fun hash(value: String): String = value.also { require(p.sha.matches(it) && it != none) }
    private fun exact(value: JSONObject, vararg fields: String) {
        require(value.keys().asSequence().toSet() == fields.toSet())
    }

    /** Match the private Rust serde_json canonical envelope, rather than
     * Android JSONObject.quote (which may escape literal slashes). All
     * scope/page/receipt field names and descriptor strings are ASCII. */
    internal fun bytes(value: Any?): ByteArray = p.utf8(buildString {
        fun text(word: String) {
            require(word.all { it.code < 128 })
            append('"')
            for (ch in word) when (ch) {
                '"','\\' -> { append('\\'); append(ch) }
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 32) append("\\u").append(ch.code.toString(16).padStart(4,'0'))
                    else append(ch)
            }
            append('"')
        }
        fun emit(x: Any?,depth: Int) {
            require(depth <= 64)
            when (x) {
                null,JSONObject.NULL -> append("null")
                is String -> text(x)
                is Boolean -> append(x.toString())
                is Number -> append(JSONObject.numberToString(x))
                is JSONArray -> {
                    append('[')
                    for (i in 0 until x.length()) {
                        if (i != 0) append(',')
                        emit(x.get(i),depth+1)
                    }
                    append(']')
                }
                is JSONObject -> {
                    append('{')
                    for ((i,k) in x.keys().asSequence().toList().sorted().withIndex()) {
                        if (i != 0) append(',')
                        text(k); append(':'); emit(x.get(k),depth+1)
                    }
                    append('}')
                }
                else -> error("Invalid whole-Library native envelope")
            }
        }
        emit(value,0)
    })

    internal fun digest(value: Any?): String =
        p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes(value)))

    /** Files uses canonical RFC v4 namespace identifiers. Derive a stable
     * per-approval private job, with a separate domain from scope, evidence
     * and capsule hashing. The UUID version does not imply random sampling. */
    internal fun jobForApproval(address: String): String {
        hash(address)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        digest.update(p.utf8("nexus.whole-library-private-job/1\u0000"))
        digest.update(ByteArray(32) { i -> address.substring(i*2,i*2+2).toInt(16).toByte() })
        val raw = digest.digest().copyOf(16)
        raw[6] = ((raw[6].toInt() and 15) or 64).toByte()
        raw[8] = ((raw[8].toInt() and 63) or 128).toByte()
        return java.nio.ByteBuffer.wrap(raw).run { java.util.UUID(long,long).toString() }
    }

    /** Authoritative adapter constructs this from a live signed LibraryApproval
     * only, never from a preview, naked "read Library" grant, or app UI fields. */
    data class Scope(val approvalSha256: String, val manifestSha256: String, val profile: String,
                     val recipeSha256: String, val eligibleCount: Long, val maximumStorageBytes: Long,
                     val job: String, val ownerSha256: String, val hostSignerSha256: String) {
        init {
            hash(approvalSha256); hash(manifestSha256); hash(recipeSha256); hash(ownerSha256); hash(hostSignerSha256)
            require(ownerSha256 != hostSignerSha256)
            require(job == jobForApproval(approvalSha256))
            require(profile == "E01" || profile == "E02")
            require(eligibleCount in 1..MAX_SAFE)
            NexusCreatorSpans.range(maximumStorageBytes)
        }
        val wire: JSONObject get() = JSONObject().put("schema", ABI).put("approvalSha256", approvalSha256)
            .put("manifestSha256", manifestSha256).put("profile", profile).put("recipeSha256", recipeSha256)
            .put("eligibleCount", eligibleCount).put("maximumStorageBytes", maximumStorageBytes)
            .put("job",job).put("ownerSha256",ownerSha256)
        val digest: String get() = NexusWholeLibraryLearningFrontier.digest(wire)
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
            require(last <= scope.eligibleCount && (first-1)/64 == (last-1)/64 &&
                this.observations.indices.all { this.observations[it].ordinal == Math.addExact(first,it.toLong()) })
        }
        val wire: JSONObject get() = JSONObject().put("schema", PAGE).put("scopeSha256", scope.digest)
            .put("priorReceiptSha256", previous?.receiptSha256 ?: none)
            .put("firstOrdinal", first).put("lastOrdinal", last)
            .put("observations", JSONArray(observations.map(Observation::wire)))
        val digest: String get() = NexusWholeLibraryLearningFrontier.digest(wire)
        val lineage: String get() = digest(JSONObject()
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
                require((last - first) < MAX_PAGE && (first-1)/64 == (last-1)/64 && step == last &&
                    (if (first == 1L) prior == none else hash(prior) != none))
                hash(wire.getString("pageSha256"))
                val bank = wire.getJSONObject("checkpoint")
                val optimizer = hash(wire.getString("optimizerSha256"))
                require(p.integer(bank,"step",1,scope.eligibleCount) == step && digest(bank) == optimizer &&
                    bank.get("sourceRevision") == scope.digest && bank.get("libraryEvidenceScope") == scope.digest &&
                    p.integer(bank.getJSONObject("cursors"),"stage-0",1,scope.eligibleCount) == step &&
                    bank.getJSONObject("parameters").length() > 0)
                return Checkpoint(scope.digest, scope.approvalSha256, last, scope.eligibleCount,
                    step, optimizer, hash(wire.getString("lineageSha256")),
                    digest(wire), p.copy(wire))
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

    /** A signed private recovery candidate is not a committed checkpoint.
     * Always reopen the verified CURRENT first and re-run authorization and
     * that exact page's preparation before promoting an uncommitted reply. */
    internal class Pending private constructor(val candidate: Checkpoint,private val pageWire: JSONObject,
                                              private val body: JSONObject) {
        enum class Match { NEXT, ALREADY_COMMITTED }

        fun match(current: Checkpoint?): Match {
            require(current == null || current.scopeSha256 == candidate.scopeSha256)
            if (current?.receiptSha256 == candidate.receiptSha256)
                return Match.ALREADY_COMMITTED
            require(pageWire.getString("priorReceiptSha256") == (current?.receiptSha256 ?: none) &&
                pageWire.getLong("firstOrdinal") == Math.addExact(current?.lastOrdinal ?: 0L,1L)) {
                "The pending Library result has no matching witnessed predecessor. Nothing was re-run."
            }
            return Match.NEXT
        }

        fun requireSamePage(page: Page): Checkpoint {
            require(digest(page.wire) == digest(pageWire)) {
                "The prepared Library window changed. Its pending result cannot be reused."
            }
            return transition(page,candidate.receipt())
        }

        fun wire(): JSONObject = p.copy(body)

        companion object {
            fun prepare(page: Page,native: JSONObject): Pending {
                val checked = transition(page,native)
                return open(page.scope,JSONObject().put("schema",PENDING).put("scopeSha256",page.scope.digest)
                    .put("page",page.wire).put("native",checked.receipt()))
            }
            fun open(scope: Scope,row: JSONObject): Pending {
                exact(row,"schema","scopeSha256","page","native")
                require(row.get("schema") == PENDING && row.get("scopeSha256") == scope.digest)
                val page = row.getJSONObject("page")
                val native = row.getJSONObject("native")
                val decoded = Checkpoint.reopen(scope,native)
                exact(page,"schema","scopeSha256","priorReceiptSha256","firstOrdinal","lastOrdinal","observations")
                require(page.get("schema") == PAGE && page.get("scopeSha256") == scope.digest &&
                    digest(page) == native.getString("pageSha256") &&
                    page.get("priorReceiptSha256") == native.get("priorReceiptSha256") &&
                    page.getLong("firstOrdinal") == native.getLong("firstOrdinal") &&
                    page.getLong("lastOrdinal") == decoded.lastOrdinal &&
                    page.getJSONArray("observations").length().toLong() ==
                    decoded.lastOrdinal - page.getLong("firstOrdinal") + 1L)
                return Pending(decoded,p.copy(page),p.copy(row))
            }
        }
    }

    /**
     * Host journal after native support. The caller must pass the real stored
     * optimizer verifier, not just compare text. All functions use the same
     * profile lease as ordinary learning. A killed process may leave orphan
     * private spans, but the only exposed cursor is the signed atomic CURRENT.
     */
    internal class Journal(private val app: Context, private val scope: Scope,
                           private val stillActive: (CancellationSignal) -> Scope,
                           private val verifyNative: (JSONObject, CancellationSignal) -> Unit,
                           private val nativeStorageBytes: (CancellationSignal) -> Long) {
        private class Stored(val head: Checkpoint,val witnessAllowance: Long)
        private fun current(create: Boolean): AtomicFile? {
            val root = File(app.noBackupFilesDir.canonicalFile,"nexus-whole-library-component-v1")
            val dir = File(root,scope.approvalSha256)
            require(root.canonicalFile == root && dir.canonicalFile == dir)
            if (!dir.exists()) {
                if (!create) return null
                check(dir.mkdirs() || dir.isDirectory)
            }
            require(dir.isDirectory)
            return record(dir,"current.json",Math.addExact(scope.journalMetadataBytes,RECORD_ALLOWANCE))
        }

        private fun record(dir: File, leaf: String, ceiling: Long): AtomicFile {
            val file = File(dir,leaf)
            for (f in listOf(file,File(file.path + ".bak"),File(file.path + ".new")))
                require(f.canonicalFile == f && (!f.exists() || f.isFile) && f.length() <= ceiling)
            return AtomicFile(file)
        }

        private fun witnessFile(current: AtomicFile, digest: String): AtomicFile =
            record(checkNotNull(current.baseFile.parentFile),"page-" + hash(digest) + ".json",16_384L)

        private fun pendingFile(current: AtomicFile): AtomicFile =
            record(checkNotNull(current.baseFile.parentFile),"pending.json",
                Math.addExact(scope.journalMetadataBytes,16_384L))

        private fun cleanCommittedPending(current: AtomicFile,head: Checkpoint) {
            val file = pendingFile(current)
            val row = NexusPhoneReview.load(file) ?: return
            // Never remove a pending result for a different scope/parent/
            // window. Ordinary resume after interrupted cleanup is harmless.
            val pending = Pending.open(scope,row)
            if (pending.match(head) == Pending.Match.ALREADY_COMMITTED) file.delete()
        }

        private fun witnessAllowance(body: JSONObject): Long =
            Math.addExact(p.utf8(p.canonical(body)).size.toLong(),RECORD_ALLOWANCE).also { require(it <= 16_384L) }

        private fun checkWitness(current: AtomicFile,head: Checkpoint): Long {
            val body = checkNotNull(NexusPhoneReview.load(witnessFile(current,head.receiptSha256)))
            exact(body,"schema","scopeSha256","receiptSha256","optimizerSha256","priorLineageSha256",
                "lineageSha256","previousAllowance","page")
            val native = head.receipt()
            val page = body.getJSONObject("page")
            val prior = body.getString("priorLineageSha256")
            val oldBytes = p.integer(body,"previousAllowance",0L,scope.maximumStorageBytes)
            require(body.get("schema") == PAGE_WITNESS && body.get("scopeSha256") == scope.digest &&
                body.get("receiptSha256") == head.receiptSha256 && body.get("optimizerSha256") == head.optimizerSha256 &&
                body.get("lineageSha256") == head.lineageSha256 &&
                digest(page) == native.getString("pageSha256") &&
                page.get("scopeSha256") == scope.digest &&
                page.get("priorReceiptSha256") == native.get("priorReceiptSha256") &&
                (if(native.getLong("firstOrdinal") == 1L) prior == none && oldBytes == 0L else hash(prior) != none && oldBytes > 0L) &&
                digest(JSONObject().put("schema","nexus.library-consumed-lineage/1").put("scopeSha256",scope.digest)
                    .put("priorLineageSha256",prior).put("pageSha256",digest(page))) == head.lineageSha256)
            return Math.addExact(oldBytes,witnessAllowance(body))
        }

        private fun verifyScope(signal: CancellationSignal) {
            signal.throwIfCanceled()
            require(stillActive(signal) == scope) { "The exact Library learning approval changed." }
            signal.throwIfCanceled()
        }

        private fun read(file: AtomicFile?, signal: CancellationSignal): Stored? {
            if (file == null) return null
            val saved = NexusPhoneReview.load(file) ?: return null
            exact(saved,"schema","scopeSha256","witnessAllowance","native")
            require(saved.get("schema") == CURRENT && saved.get("scopeSha256") == scope.digest)
            val native = saved.getJSONObject("native")
            val head = Checkpoint.reopen(scope,native)
            val allowance = checkWitness(file,head)
            require(p.integer(saved,"witnessAllowance",1L,scope.maximumStorageBytes) == allowance)
            verifyNative(p.copy(native),signal)
            return Stored(head,allowance)
        }

        internal fun status(signal: CancellationSignal): Checkpoint? =
            NexusIntegratedExecutables.learningLease(app,scope.profile) {
                verifyScope(signal)
                read(current(create = false),signal)?.head.also { verifyScope(signal) }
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
                    val locationBefore = current(create = false)
                    val old = read(locationBefore,signal)
                    val prior = old?.head
                    val retainedPending = locationBefore?.let { NexusPhoneReview.load(pendingFile(it)) }
                        ?.let { Pending.open(scope,it) }
                    val pending = when (retainedPending?.match(prior)) {
                        Pending.Match.ALREADY_COMMITTED -> {
                            cleanCommittedPending(checkNotNull(locationBefore),checkNotNull(prior))
                            null
                        }
                        Pending.Match.NEXT -> retainedPending
                        null -> null
                    }
                    if (prior?.complete == true) return@exclusive prior
                    val cursor = prior?.lastOrdinal ?: 0L
                    val limit = minOf(MAX_PAGE.toLong(), scope.eligibleCount - cursor).toInt()
                    val observations = prepare(cursor,limit)
                    require(observations.size in 1..limit)
                    val page = Page(scope,prior,observations)
                    NexusLessonCustody.enroll(app,signal) {
                        verifyScope(signal)
                        authorizePage(page,signal)
                        val checked = if (pending != null) {
                            // Re-derived samples and exact originals must
                            // match the signed candidate before native readback.
                            pending.requireSamePage(page)
                        } else {
                            val native = operation(page,signal)
                            val stage = Pending.prepare(page,native)
                            // Android pause can arrive immediately after the
                            // non-interruptible JNI returns. Seal that *already
                            // returned* result without publishing it, then obey
                            // the original cancel signal at the next boundary.
                            // Use no detached signal for native execution.
                            val sealing = CancellationSignal()
                            verifyScope(sealing)
                            authorizePage(page,sealing)
                            val location = checkNotNull(current(create = true))
                            val file = pendingFile(location)
                            val candidate = stage.wire()
                            val extent = Math.addExact(p.utf8(p.canonical(candidate)).size.toLong(),RECORD_ALLOWANCE)
                            val previousEnvelope = location.baseFile.length()
                            val metered = Math.addExact(nativeStorageBytes(sealing),
                                Math.addExact(old?.witnessAllowance ?: 0L,Math.addExact(previousEnvelope,extent)))
                            require(extent <= Math.addExact(scope.journalMetadataBytes,16_384L) &&
                                metered <= scope.maximumStorageBytes &&
                                NexusPhoneBudget.spendable(checkNotNull(location.baseFile.parentFile)) >= extent + 4096L) {
                                "The approved storage cannot retain the pending Library result. The prior checkpoint was kept."
                            }
                            require(NexusPhoneReview.load(file) == null)
                            NexusPhoneReview.save(file,candidate)
                            val reopened = checkNotNull(NexusPhoneReview.load(file))
                            require(p.same(reopened,candidate))
                            stage.candidate
                        }
                        signal.throwIfCanceled()
                        verifyNative(checked.receipt(),signal)
                        // Optimizer descriptors remain only in the CURRENT and
                        // native retained generations. Keep lightweight, signed
                        // consumed page pins for later lineage investigation.
                        val witness = JSONObject().put("schema",PAGE_WITNESS).put("scopeSha256",scope.digest)
                            .put("receiptSha256",checked.receiptSha256).put("optimizerSha256",checked.optimizerSha256)
                            .put("priorLineageSha256",prior?.lineageSha256 ?: none)
                            .put("lineageSha256",checked.lineageSha256).put("previousAllowance",old?.witnessAllowance ?: 0L)
                            .put("page",page.wire)
                        val allowance = Math.addExact(old?.witnessAllowance ?: 0L,witnessAllowance(witness))
                        val saved = JSONObject().put("schema",CURRENT).put("scopeSha256",scope.digest)
                            .put("witnessAllowance",allowance).put("native",checked.receipt())
                        val location = checkNotNull(current(create = true))
                        val signedBytes = p.utf8(p.canonical(saved)).size.toLong()
                        val nativeBytes = nativeStorageBytes(signal)
                        val pendingBytes = pendingFile(location).baseFile.length()
                        require(nativeBytes >= 0L && pendingBytes > 0L && signedBytes <= scope.journalMetadataBytes &&
                            Math.addExact(nativeBytes,Math.addExact(allowance,
                                Math.addExact(pendingBytes,Math.addExact(signedBytes,RECORD_ALLOWANCE)))) <=
                            scope.maximumStorageBytes &&
                            NexusPhoneBudget.spendable(checkNotNull(location.baseFile.parentFile)) >=
                            Math.addExact(witnessAllowance(witness),Math.addExact(Math.multiplyExact(signedBytes,2L),4096L))) {
                            "The exact Library storage allowance is not enough for this checkpoint. The prior checkpoint was kept."
                        }
                        val pageFile = witnessFile(location,checked.receiptSha256)
                        val existing = NexusPhoneReview.load(pageFile)
                        if (existing == null) NexusPhoneReview.save(pageFile,witness)
                        else require(p.same(existing,witness))
                        require(checkWitness(location,checked) == allowance)
                        verifyScope(signal)
                        authorizePage(page,signal)
                        signal.throwIfCanceled()
                        NexusPhoneReview.save(location,saved)
                        val reopened = checkNotNull(NexusPhoneReview.load(location))
                        require(p.same(saved,reopened))
                        cleanCommittedPending(location,checked)
                        checked
                    }
                }
            }
    }
}
