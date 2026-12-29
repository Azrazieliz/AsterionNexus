package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.AtomicFile
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.asterion.nexus.NexusCreatorTask.Stage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Private, per-attempt WorkManager handoff. No intent extras, keys, objectives
 * or document references in WorkManager. This receipt never grants execution:
 * the native core reopens the inputs and checks its own trust on every run. */
internal object NexusCreatorJobs {
    private const val MAX_RECORD = 384 * 1024
    private val signals = mutableMapOf<String, CancellationSignal>()
    private val activeInputs = mutableMapOf<String,NexusCreatorTask>()
    private val version = MutableStateFlow(0L)
    val changes = version.asStateFlow()

    private fun root(c: Context) = File(c.noBackupFilesDir, "nexus-creator-jobs").also {
        check(it.isDirectory || it.mkdirs() || it.isDirectory)
    }

    private fun file(c: Context, id: String): AtomicFile {
        require(NexusCreatorTask.validId(id))
        return AtomicFile(File(root(c), "$id.json"))
    }

    private fun inputs(c: Context,id:String):AtomicFile{
        require(NexusCreatorTask.validId(id))
        return AtomicFile(File(root(c),"$id.inputs"))
    }

    private fun ids(c: Context): List<String> = checkNotNull(root(c).list()).asSequence()
        .map { it.removeSuffix(".bak").removeSuffix(".json") }
        .filter { NexusCreatorTask.validId(it) }.distinct().toList()

    private fun read(c: Context, id: String, known:NexusCreatorTask?=null): NexusCreatorTask? {
        val record = file(c, id)
        try {
            return record.openRead().use {
                val size = it.channel.size()
                require(size in 1..MAX_RECORD.toLong())
                val bytes = ByteArray(size.toInt())
                java.io.DataInputStream(it).readFully(bytes)
                require(it.read() == -1)
                val row=JSONObject(String(bytes, Charsets.UTF_8))
                if(row.getInt("version")!=3)NexusCreatorTask.read(id,row)
                else{
                    val digest=row.getString("inputDigest")
                    // A worker already verified the immutable input once.
                    // Ordinary progress still rereads every mutable receipt
                    // and checks the exact same input pin without O(n) I/O.
                    val selected=if(known?.id==id&&known.inputDigest==digest)known.objective to known.originals
                    else NexusCreatorInputs.read(inputs(c,id),id).let{
                        require(it.digest==digest){"The saved Creator input manifest changed"}
                        it.objective to it.originals
                    }
                    NexusCreatorTask.read(id,row,selected)
                }
            }
        } catch (missing: FileNotFoundException) {
            if (record.baseFile.exists()) throw missing
            return null
        }
    }

    /** All journal mutations and signal registration are serialized. Never
     * hold this monitor across a provider, WorkManager or native call. */
    private fun save(c: Context, task: NexusCreatorTask): NexusCreatorTask {
        val retained=if(task.inputDigest==null){
            val manifest=NexusCreatorInputs.install(inputs(c,task.id),task)
            task.copy(inputDigest=manifest.digest,originals=manifest.originals)
        }else task
        val next = retained.copy(updated = System.currentTimeMillis())
        val bytes = next.metadata().toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_RECORD)
        val record = file(c, next.id)
        val stream = record.startWrite()
        try {
            stream.write(bytes)
            record.finishWrite(stream)
        } catch (error: Throwable) {
            record.failWrite(stream)
            throw error
        }
        check(read(c, next.id, next) == next)
        version.update { it + 1 }
        return next
    }

    data class History(val tasks: List<NexusCreatorTask>, val damaged: Int)
    fun history(c: Context): History {
        var damaged = 0
        val rows = ids(c).mapNotNull { id ->
            try { synchronized(this) { read(c, id,activeInputs[id]) } } catch (_: Exception) { damaged++; null }
        }
        return History(rows.sortedByDescending { it.updated }, damaged)
    }

    // A profile filter never enables a continuation, inference or fitting.
    val studyProfiles = NexusCreatorContinuation.profiles + "E03"
    fun study(task: NexusCreatorTask, profile: String) =
        profile in studyProfiles && task.profile == profile && task.acquire && task.setup == null

    /** Workspace shortcut only. Stop at the first matching local receipt.
     * Do not open parameters, originals or provider sessions for the menu. */
    fun hasStudy(c: Context, profile: String): Boolean {
        require(profile in studyProfiles)
        return hasReadableStudy(ids(c), profile) { id -> synchronized(this) { read(c, id) } }
    }

    internal fun hasReadableStudy(ids: Iterable<String>, profile: String,
                                  readOne: (String) -> NexusCreatorTask?): Boolean {
        require(profile in studyProfiles)
        return ids.any { id ->
            // History still exposes damaged rows. One unreadable sibling
            // must not hide a different, usable retained study.
            val task = try {
                readOne(id)
            } catch (_: Exception) {
                null
            }
            task != null && study(task, profile)
        }
    }

    fun setups(c: Context): List<NexusCreatorTask.Setup> =
        NexusCreatorCore.setups(c).map(NexusCreatorTask.Setup::read)

    fun acquisitionAvailable(): Boolean = try {
        NexusCreatorCore.initialAcquisitionAvailable()
    } catch (_: LinkageError) { false }
      catch (_: Exception) { false }

    private fun requireInputs(c: Context, task: NexusCreatorTask, retain: Boolean) {
        if (task.acquire && !acquisitionAvailable()) throw UnsupportedOperationException()
        if (task.setup != null && setups(c).singleOrNull { it.id == task.setup.id } != task.setup)
            throw SecurityException("The selected setup changed. Check its exact signed grant in Acquisition.")
        task.originals.forEachIndexed { index, original ->
            val uri = Uri.parse(original.uri)
            if (uri.scheme != "content" || uri.authority.isNullOrBlank()) throw SecurityException("Invalid document.")
            if (retain) NexusRetainedRead.retain(c, uri)
            if (!NexusRetainedRead.has(c, uri)) throw SecurityException("Restore access to original " + (index + 1) + ".")
        }
    }

    /** Re-selecting the missing document restores a permission only. No path,
     * name, or new document may silently replace an admitted original. */
    fun restore(c: Context, task: NexusCreatorTask, selected: List<Uri>) {
        synchronized(this) { check(task.canResume && read(c, task.id) == task) }
        require(selected.isNotEmpty() && selected.size <= task.originals.size)
        val required = task.originals.map { Uri.parse(it.uri) }
        require(selected.all { choice -> required.any { NexusRetainedRead.repairMatches(it, choice, false) } })
        selected.forEach { NexusRetainedRead.retain(c, it) }
        requireInputs(c, task, retain = false)
    }

    fun submit(c: Context, profile: String, objective: String, originals: List<NexusCreatorTask.Original>,
               setup: NexusCreatorTask.Setup?, acquire: Boolean = false): String {
        val task = NexusCreatorTask(UUID.randomUUID().toString(), profile, objective, originals.toList(), setup,
            System.currentTimeMillis(), acquire = acquire)
        requireInputs(c, task, retain = true)
        val saved = synchronized(this) {
            if (setup != null) {
                val previous = history(c).tasks.find { it.setup?.id == setup.id }
                if (previous != null) {
                    check(previous.setup == setup)
                    return previous.id
                }
            }
            check(read(c, task.id) == null)
            save(c, task)
        }
        enqueue(c, saved)
        return saved.id
    }

    fun resume(c: Context, previous: NexusCreatorTask) {
        val next = previous.resume()
        requireInputs(c, next, retain = false)
        val saved = synchronized(this) {
            check(read(c, previous.id) == previous && previous.workName !in signals)
            save(c, next)
        }
        enqueue(c, saved)
    }

    fun inspect(c: Context, task: NexusCreatorTask, signal: CancellationSignal) {
        val setup = checkNotNull(task.setup)
        synchronized(this) { check(task.stage == Stage.REVIEW && read(c, task.id) == task) }
        signal.throwIfCanceled()
        val actual = NexusCreatorCore.inspectReviewed(c, setup.jobId, setup.id, task.profile, task.objective,
            checkNotNull(task.revision), checkNotNull(task.sha256), signal)
        signal.throwIfCanceled()
        val checked = task.inspected(actual)
        synchronized(this) {
            check(read(c, task.id) == task)
            save(c, checked)
        }
    }

    /** Ephemeral inspection only. No enqueue, resume, receipt update or prompt
     * persistence. Do not disclose a late answer after its job changed. */
    fun continueSequence(c: Context, task: NexusCreatorTask, fit: NexusCreatorFit, prompt: String,
                         signal: CancellationSignal): NexusCreatorContinuation {
        signal.throwIfCanceled()
        require(NexusCreatorContinuation.eligible(task, fit) && NexusCreatorCore.validSequenceText(prompt))
        require(NexusCreatorCore.continuationAvailable())
        synchronized(this) { check(read(c, task.id) == task) }
        val row = NexusCreatorCore.continueSequence(c, task.id, task.profile, fit.approvalBinding, fit.digest, prompt, signal)
        signal.throwIfCanceled()
        synchronized(this) { check(read(c, task.id) == task) }
        return NexusCreatorContinuation.read(task, fit, prompt, row)
    }

    /** Inspect only the last committed E03 observation, not a reconstruction.
     * Hold the normal draft lock across native revalidation and the bounded
     * read. No original, grant, key or path comes from the screen. */
    fun observedMesh(c: Context, task: NexusCreatorTask, fit: NexusCreatorFit): NexusCreatorMesh {
        require(task.profile == "E03" && fit.mesh != null)
        synchronized(this) { check(read(c, task.id) == task) }
        val value = NexusCreatorDrafts(c, task.id).exclusive {
            val current = NexusCreatorFit.read(task, checkNotNull(NexusCreatorTraining.inspect(c, task.id)))
            require(current == fit)
            val bytes = NexusCreatorSpans.observed(c.noBackupFilesDir, task.id, fit.mesh.sample)
            NexusCreatorMesh.read(task, current, bytes)
        }
        synchronized(this) { check(read(c, task.id) == task) }
        return value
    }

    fun cancel(c: Context, task: NexusCreatorTask) {
        val signal = synchronized(this) {
            val current = read(c, task.id) ?: return
            if (current.attempt != task.attempt || !current.canCancel) return
            save(c, current.cancel())
            signals[current.workName]
        }
        // Never lose a late native commit by forcibly completing a running
        // worker. A queued activation checks the journal again before starting.
        if (signal != null) signal.cancel()
        else WorkManager.getInstance(c).cancelUniqueWork(task.workName)
    }

    private fun enqueue(c: Context, task: NexusCreatorTask) {
        try {
            val approval = if (task.acquire) NexusCreatorFit.binding(task) else ""
            val work = OneTimeWorkRequestBuilder<NexusCreatorWorker>()
                .setInputData(workDataOf("id" to task.id, "attempt" to task.attempt, "approval" to approval))
                .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
                .build()
            WorkManager.getInstance(c).enqueueUniqueWork(task.workName, ExistingWorkPolicy.KEEP, work)
                .result.get(30, TimeUnit.SECONDS)
        } catch (_: Exception) {
            synchronized(this) {
                val current = read(c, task.id)
                if (current == task) save(c, current.failed("Android could not confirm the launch. Resume to try again."))
            }
        }
    }

    /** Only bridge a missed enqueue. A process killed during a native step
     * requires explicit resume; never replay a fit or publication on launch. */
    fun recover(c: Context) {
        history(c).tasks.filter { it.inFlight }.forEach { task ->
            val queued = synchronized(this) {
                if (read(c, task.id) != task || task.workName in signals) null
                else if (task.stage == Stage.QUEUED) task
                else { save(c, task.interrupted()); null }
            }
            if (queued != null) enqueue(c, queued)
        }
    }

    fun execute(c: Context, id: String, attempt: Long, signal: CancellationSignal, approval: String) {
        val task = synchronized(this) {
            val current = read(c, id) ?: return
            if (current.attempt != attempt || current.workName in signals) return
            val expected = if (current.acquire) NexusCreatorFit.binding(current) else ""
            if (expected != approval) {
                if (current.stage == Stage.QUEUED)
                    save(c, current.failed("The saved request differs from the submitted selection. Review it again.", blocked = true))
                return
            }
            val start = current.start()
            if (start == null) {
                if (current.inFlight) save(c, current.interrupted())
                return
            }
            save(c, start).also { signals[it.workName] = signal;activeInputs[id]=it }
        }
        fun update(change: (NexusCreatorTask) -> NexusCreatorTask) = synchronized(this) {
            val latest = read(c, id, task)
            if (latest?.attempt == attempt && signals[task.workName] === signal) {
                val next = change(latest)
                if (next != latest) save(c, next)
            }
        }
        try {
            signal.throwIfCanceled()
            requireInputs(c, task, retain = false)
            signal.throwIfCanceled()
            val receipt = NexusCreatorCore.run(c, id, task.profile, task.objective,
                task.originals.map { Uri.parse(it.uri) }, signal, task.setup?.id, task.acquire) { message ->
                signal.throwIfCanceled()
                update { it.progress(message) }
            }
            update { it.resolve(receipt) }
        } catch (_: OperationCanceledException) {
            update { it.interrupted() }
        } catch (_: UnsupportedOperationException) {
            update { it.failed("The embedded runtime doesn’t support this acquisition. No fallback was used.", blocked = true) }
        } catch (_: SecurityException) {
            update { it.failed(if (task.setup == null) "Restore the exact original documents before resuming."
                else "The retained setup or its access changed. Check the original grant in Acquisition.", blocked = true) }
        } catch (_: LinkageError) {
            update { it.failed("The native Asterion runtime is unavailable on this device.", blocked = true) }
        } catch (_: Exception) {
            update { if (signal.isCanceled) it.interrupted() else
                it.failed("The Creator stopped without a valid receipt. Check the inputs and resume.") }
        } finally {
            synchronized(this) { signals.remove(task.workName);activeInputs.remove(id) }
        }
    }
}

class NexusCreatorWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    private val signal = CancellationSignal()
    override fun onStopped() { signal.cancel(); super.onStopped() }
    override fun doWork(): Result {
        val id = inputData.getString("id") ?: return Result.failure()
        val attempt = inputData.getLong("attempt", 0)
        if (!NexusCreatorTask.validId(id) || attempt < 1) return Result.failure()
        return try {
            if (isStopped) signal.cancel()
            NexusCreatorJobs.execute(applicationContext, id, attempt, signal, inputData.getString("approval").orEmpty())
            // This disposition is about the handoff only. The actual user-
            // visible outcome comes exclusively from the persisted receipt.
            Result.success()
        } catch (_: Exception) { Result.failure() }
    }
}
