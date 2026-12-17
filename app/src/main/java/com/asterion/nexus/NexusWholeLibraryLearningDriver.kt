package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.system.Os
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec

/**
 * Whole-Library visual driver. Only available when Files supplies the
 * distinct streamed optimizer AND its stored-state verifier. Never falls
 * back to initial acquisition or counts a roster as learning.
 */
internal object NexusWholeLibraryLearningDriver {
    private val approvals = NexusWholeLibraryApproval
    private val wire = NexusWholeLibraryWire
    private val frontier = NexusWholeLibraryLearningFrontier
    private val p = NexusCorpusProtocol
    private val keys = NexusExecutableKeys

    private class Bridge(val advance: Method,val verify: Method)
    @Volatile private var linkedBridge: Bridge? = null
    private val probeOnce = lazy(LazyThreadSafetyMode.SYNCHRONIZED,::probeLinkedBridge)

    /** Run only off the main thread. The additional method performs a real,
     * harmless native linkage check. An older Java-only recipe stamp can
     * never advertise this screen, even if the reflected methods exist. */
    fun primeAvailability(profile: String): Boolean {
        if (!NexusLibraryLearningApproval.supports(profile)) return false
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
        linkedBridge = probeOnce.value
        return linkedBridge != null
    }

    private fun probeLinkedBridge(): Bridge? = try {
        linkedMethods(Class.forName("org.asterion.runtime.InitialAcquisition",false,javaClass.classLoader))
    } catch (_: ReflectiveOperationException) { null } catch (_: LinkageError) { null }
      catch (_: SecurityException) { null }

    private fun linkedMethods(api: Class<*>): Bridge? = try {
        val marker = api.getMethod("linkedWholeLibraryVisualComponentSchema")
        val tail = listOf(PublicKey::class.java,PublicKey::class.java,File::class.java,java.lang.Long.TYPE)
        fun method(name: String, arrays: Int, result: Class<*>): Method? {
            val type = (List(arrays) { ByteArray::class.java } + tail).toTypedArray()
            return api.getMethod(name,*type).takeIf { Modifier.isStatic(it.modifiers) && it.returnType == result }
        }
        val advance = method("advanceLibraryVisualComponentStored",11,ByteArray::class.java)
        val verify = method("verifyLibraryVisualComponentStored",7,java.lang.Void.TYPE)
        if (advance != null && verify != null && Modifier.isStatic(marker.modifiers) &&
            marker.returnType == String::class.java && marker.invoke(null) == wire.RECIPE) Bridge(advance,verify) else null
    } catch (_: ReflectiveOperationException) { null } catch (_: LinkageError) { null }
      catch (_: SecurityException) { null }

    /** Neutral shape/linkage fixture only; never probes real phone data. */
    internal fun linkedForFixture(api: Class<*>): Boolean = linkedMethods(api) != null

    fun available(profile: String): Boolean = NexusLibraryLearningApproval.supports(profile) && linkedBridge != null

    private class Opening(val scope: NexusWholeLibraryLearningFrontier.Scope,
                          val approval: NexusWholeLibraryApproval.LibraryApproval,
                          val witness: NexusWholeLibraryApproval.LibraryWitness,
                          val owner: PublicKey,val host: PublicKey,val course: NexusCreatorCurriculum,
                          val proposal: JSONObject,val bridge: Bridge)
    private fun opening(c: Context,address: String,signal: CancellationSignal): Opening {
        // Do not open approval storage, keys, or a provider for an unsupported ABI.
        val native = linkedBridge ?: throw NexusLibraryLearningApproval.Unavailable(
            "This installation cannot yet run a whole-Library visual learning session.")
        val approved = approvals.requireLibraryActive(c,address,signal)
        require(approved.recipeVersion == wire.RECIPE && NexusLibraryLearningApproval.supports(approved.profile))
        val witness = approvals.requireLibraryWitness(c,address,0,signal)
        val owner = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(witness.ownerSpki))
        val host = keys.existingOperator()
            ?: throw NexusLibraryLearningApproval.Unavailable("This phone’s original Library session verifier is unavailable.")
        val job = frontier.jobForApproval(address)
        val course = NexusCreatorCurriculum(job,approved.profile,address,1)
        val proposal = course.wholeLibraryVisualPlan(approved.eligibleCount,frontier.MAX_PAGE)
        val scope = NexusWholeLibraryLearningFrontier.Scope(address,approved.manifestSha256,approved.profile,
            frontier.digest(proposal),approved.eligibleCount,approved.approvedStorageBytes,job,
            wire.digest(owner.encoded),wire.digest(host.encoded))
        require(scope.ownerSha256 == approved.authority.keyPin &&
            wire.digest(witness.authorityBytes) == address && witness.ownerSpki.contentEquals(owner.encoded))
        signal.throwIfCanceled()
        return Opening(scope,approved,witness,owner,host,course,proposal,native)
    }

    private fun spanRoot(c: Context, job: String): File =
        File(c.noBackupFilesDir.canonicalFile,"nexus-creator-components/$job/spans").also {
            require(p.uuid.matches(job) && it.canonicalFile == it)
        }

    private fun signerStill(o: Opening,signal: CancellationSignal) {
        signal.throwIfCanceled()
        require(keys.existingOperator()?.encoded?.contentEquals(o.host.encoded) == true) { "The phone’s learning verifier identity changed." }
    }

    private fun nativeCall(method: Method,signal: CancellationSignal,vararg args: Any,
                           keepCompleted: Boolean = false): Any? {
        signal.throwIfCanceled()
        return try {
            method.invoke(null,*args).also { if (!keepCompleted) signal.throwIfCanceled() }
        } catch (failure: InvocationTargetException) {
            signal.throwIfCanceled()
            val code = failure.cause?.message?.substringBefore(':')?.takeIf { it.matches(Regex("E_[A-Z_]{1,48}")) }
            throw NexusLibraryLearningApproval.Unavailable(
                "Whole-Library learning stopped before saving the next slice" +
                    (code?.let { " ($it)" } ?: "") + ". The last verified checkpoint was kept.")
        }
    }

    private fun journal(c: Context,o: Opening): NexusWholeLibraryLearningFrontier.Journal {
        val scopeRaw = frontier.bytes(o.scope.wire)
        val recipeRaw = frontier.bytes(o.proposal)
        return NexusWholeLibraryLearningFrontier.Journal(c,o.scope,stillActive = { signal ->
            val current = approvals.requireLibraryActive(c,o.scope.approvalSha256,signal)
            require(current.authority == o.approval.authority &&
                current.approvalSha256 == o.scope.approvalSha256) { "The exact Library permission changed." }
            signerStill(o,signal)
            o.scope
        },verifyNative = { receipt,signal ->
            signerStill(o,signal)
            val root = spanRoot(c,o.scope.job)
            require(root.isDirectory) { "The exact stored visual optimizer is unavailable." }
            val raw = frontier.bytes(receipt)
            require(raw.size.toLong() <= o.scope.journalMetadataBytes)
            NexusNativeHost.initialize(c)
            nativeCall(o.bridge.verify,signal,scopeRaw,keys.sign(scopeRaw),recipeRaw,raw,keys.sign(raw),
                o.witness.authorityBytes,o.witness.ownerProof,o.owner,o.host,root,o.scope.maximumStorageBytes)
        },nativeStorageBytes = { signal ->
            val root = spanRoot(c,o.scope.job)
            require(root.isDirectory)
            var bytes = 0L
            Files.newDirectoryStream(root.toPath()).use { entries ->
                for (file in entries) {
                    signal.throwIfCanceled()
                    require(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))
                    bytes = Math.addExact(bytes,Files.size(file))
                    require(bytes <= o.scope.maximumStorageBytes)
                }
            }
            bytes
        })
    }

    /** Only an actual native-verified committed optimizer is reportable. */
    fun status(c: Context,address: String,signal: CancellationSignal): NexusWholeLibraryLearningFrontier.Checkpoint? {
        val o = opening(c,address,signal)
        return journal(c,o).status(signal)
    }

    private data class Stat(val device: Long,val inode: Long,val bytes: Long,val mode: Int,
                            val modified: Long,val modifiedNanos: Long,val changed: Long,val changedNanos: Long)
    private fun stamp(c: Context, item: NexusRegistry.Item,signal: CancellationSignal): Stat {
        signal.throwIfCanceled()
        val stat = Os.lstat(NexusRegistry(c).original(item).path)
        return Stat(stat.st_dev,stat.st_ino,stat.st_size,stat.st_mode,stat.st_mtime,stat.st_mtim.tv_nsec,
            stat.st_ctime,stat.st_ctim.tv_nsec)
    }

    private data class Prepared(val source: NexusWholeLibraryWire.Source,val sample: JSONObject,
                                val identity: NexusSymbolicRequest.Sample,val stat: Stat)

    private fun unavailable(row: NexusWholeLibraryWire.Source,reason: String): NexusLibraryLearningApproval.Unavailable {
        val name = row.displayName.substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
            .trim().take(100).ifBlank { "unnamed picture" }
        return NexusLibraryLearningApproval.Unavailable(
            "Library original ${row.ordinal} ($name) $reason. The roster was not shortened; no new learning slice was saved."
        )
    }

    /** Explicit foreground action, one covered native page per call. Callers
     * stop by cancelling, not by rolling back an already committed head. */
    fun advance(c: Context,address: String,signal: CancellationSignal,
                progress: (String) -> Unit): NexusWholeLibraryLearningFrontier.Checkpoint {
        val o = opening(c,address,signal)
        val scope = o.scope
        val envelope = JSONObject().put("schema","asterion.initial-native-acquisition/1")
            .put("job",scope.job).put("profile",scope.profile).put("proposal",o.proposal)
        var selected = emptyList<Prepared>()
        var witness: NexusWholeLibraryApproval.LibraryWitness? = null
        return journal(c,o).advance(signal,prepare = { after,limit ->
            val next = Math.addExact(after,1L)
            val leaf = wire.pageOf(next)
            val leafEnd = Math.addExact(wire.firstOf(leaf),wire.PAGE_SIZE.toLong()-1L)
            val take = minOf(limit.toLong(),leafEnd-after).toInt()
            val roster = approvals.requireLibraryPage(c,address,after,take,signal)
            require(roster.sources.size == take && roster.sources.indices.all { roster.sources[it].ordinal == next+it })
            val sourceProof = approvals.requireLibraryWitness(c,address,leaf,signal)
            require(sourceProof.authorityBytes.contentEquals(o.witness.authorityBytes) &&
                sourceProof.ownerSpki.contentEquals(o.witness.ownerSpki) &&
                roster.sources.all { sourceProof.sources.contains(it) })
            val failures = mutableMapOf<Long,String>()
            val prepared = approvals.prepareLibraryPage(c,address,roster.sources,signal) { source,item ->
                progress("Checking original ${source.ordinal} of ${scope.eligibleCount}")
                val before = stamp(c,item,signal)
                val sample = try {
                    NexusLibraryLearningExecution.wholeLibraryVisualSample(c,item,source.ordinal,scope.profile,o.course,signal)
                } catch (problem: NexusLibraryLearningExecution.WholeLibraryVisualIneligible) {
                    failures[source.ordinal] = problem.message ?: "could not supply a supported image region"
                    null
                }
                sample?.let {
                    require(stamp(c,item,signal) == before) { "An approved image changed during observation." }
                    Prepared(source,it,NexusSymbolicRequest.sample(envelope,it,check=signal::throwIfCanceled),before)
                }
            }.map { it.sample }
            val omitted = roster.sources.firstOrNull { row -> prepared.none { it.source == row } }
            if (omitted != null) {
                val reason = failures[omitted.ordinal]?.let { "could not supply a supported image region ($it)" }
                    ?: "is protected, changed, or not available locally"
                throw unavailable(omitted,reason)
            }
            require(prepared.map(Prepared::source) == roster.sources)
            selected = prepared
            witness = sourceProof
            selected.map {
                NexusWholeLibraryLearningFrontier.Observation(it.source.ordinal,it.source.pin.locationId,
                    it.source.pin.sha256,it.identity.sha,it.identity.bytes)
            }
        },authorizePage = { page,stop ->
            val exact = approvals.requireLibraryPage(c,address,page.first-1,page.observations.size,stop)
            require(exact.sources == selected.map(Prepared::source))
            val current = NexusLibraryLearningApproval.resolveExact(c,exact.sources.map { it.pin },stop)
            require(current.size == selected.size)
            for (i in current.indices) {
                if (stamp(c,current[i],stop) != selected[i].stat)
                    throw unavailable(selected[i].source,"changed after preparation")
            }
            signerStill(o,stop)
        },operation = { page,stop ->
            progress("Learning on this phone · originals ${page.first}–${page.last} of ${scope.eligibleCount}")
            val root = spanRoot(c,scope.job)
            NexusPhoneBudget.beforeSlice(c,stop,scope.job,scope.maximumStorageBytes)
            val input = p.copy(envelope).put("authority",JSONObject().put("partition","construction")
                .put("learningAllowed",true).put("sealedTruth",false)
                .put("maximumStorageBytes",scope.maximumStorageBytes)
                .put("originals",JSONArray(selected.map { it.source.pin.sha256 })))
                .put("samples",JSONArray(selected.map(Prepared::sample)))
            try {
                val staged = NexusCreatorSpans(root).stage(input,stop::throwIfCanceled).getJSONArray("samples")
                require(staged.length() == selected.size && selected.indices.all { i ->
                    staged.getJSONObject(i).getString("sampleSha256") == selected[i].identity.sha &&
                        staged.getJSONObject(i).getInt("sampleBytes") == selected[i].identity.bytes
                })
                val source = checkNotNull(witness)
                val siblings = JSONArray(source.siblings.map {
                    JSONObject().put("level",it.level).put("position",it.position).put("digest",it.digest)
                })
                val scopeRaw = frontier.bytes(scope.wire)
                val recipeRaw = frontier.bytes(o.proposal)
                val pageRaw = frontier.bytes(page.wire)
                val priorRaw = page.previous?.let { frontier.bytes(it.receipt()) } ?: ByteArray(0)
                val priorProof = if (priorRaw.isEmpty()) ByteArray(0) else keys.sign(priorRaw)
                signerStill(o,stop)
                // Custody remains held by the journal. Future hold-out or
                // withdrawal cannot race the receipt/commit boundary.
                NexusNativeHost.initialize(c)
                val result = nativeCall(o.bridge.advance,stop,scopeRaw,keys.sign(scopeRaw),recipeRaw,
                    pageRaw,keys.sign(pageRaw),priorRaw,priorProof,source.authorityBytes,source.ownerProof,
                    source.leafBytes,frontier.bytes(siblings),o.owner,o.host,root,scope.maximumStorageBytes,
                    keepCompleted=true) as ByteArray
                require(result.size.toLong() in 1..scope.journalMetadataBytes)
                NexusJournalWire.decode(result,scope.journalMetadataBytes.toInt()).also {
                    require(result.contentEquals(frontier.bytes(it))) { "The native checkpoint's canonical bytes changed." }
                }
            } finally {
                // Natively consumed observation pages are reproducible from
                // the authorized originals. Retain the signed provenance and
                // the actual optimizer spans, not page tensors from every
                // file. Retire only exact files this job just constructed.
                for (prepared in selected) retireObservation(root,prepared.identity)
            }
        })
    }

    private fun retireObservation(root: File, pin: NexusSymbolicRequest.Sample) {
        try {
            val file = File(root,"sample-" + pin.sha + ".json")
            if (file.canonicalFile != file) return
            if (!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS) ||
                Files.size(file.toPath()) != pin.bytes.toLong()) return
            val bytes = file.inputStream().use { input ->
                val data = ByteArray(pin.bytes)
                java.io.DataInputStream(input).readFully(data)
                if (input.read() != -1) return
                data
            }
            if (wire.digest(bytes) == pin.sha) Files.deleteIfExists(file.toPath())
        } catch (_: java.io.IOException) {
            // Recoverable leftover from this exact page. Native signed storage
            // accounting still applies, and the next retry authenticates it.
        } catch (_: SecurityException) {
            // Never replace a target when the storage boundary cannot be proved.
        }
    }
}
