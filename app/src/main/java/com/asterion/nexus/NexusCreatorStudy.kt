package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** Reopen a completed, privately retained Creator study without resubmitting
 * a learning request. The identity record locates a journal, never proves it.
 * A study, a prepared trial and a generally usable producer are distinct. */
internal object NexusCreatorStudy {
    private val integrated = NexusIntegratedExecutables
    private const val PROFILE = "E09"
    data class Selection(val job: String, val approval: String, val request: String, val checkpoint: String) {
        fun matches(pin: NexusCreatorIntake.Pin) = job == pin.job && approval == pin.binding
    }
    data class Readback(val study: NexusGenesisJobs.CreatorStudy, val detail: String, val needsWriting: Boolean = false)

    internal fun selection(row: JSONObject): Selection {
        require(row.get("profile") == PROFILE && row.get("complete") == true &&
            row.getLong("step") == 16L && row.getLong("steps") == 16L)
        val job = row.getString("job")
        require(NexusCorpusProtocol.uuid.matches(job))
        return Selection(job, NexusGenesisInput.hash(row.getString("approvalBinding")),
            NexusGenesisInput.hash(row.getString("requestSha256")), NexusGenesisInput.hash(row.getString("checkpointSha256")))
    }

    fun latest(c: Context) = integrated.acquisition(c, PROFILE)?.let(::selection)

    /** Verify only the exact independently enrolled and locally retained
     * acquisition. The existing idle lease cannot start a second trainer.
     * Do not consult or alter the active edition or prepare a trial here. */
    fun pretrainingReadback(c:Context,selected:Selection,signal:CancellationSignal):NexusGenesisJobs.CreatorStudy?=
        integrated.tryExistingLearningLease(c,PROFILE){
            verifyAcquired(c,selected,signal)
        }

    private fun verifyAcquired(c:Context,selected:Selection,signal:CancellationSignal):NexusGenesisJobs.CreatorStudy {
        signal.throwIfCanceled()
        require(latest(c)==selected)
        NexusNativeHost.initialize(c)
        val proof=NexusCreatorDrafts(c,selected.job).exclusive{
            val input=requireNotNull(NexusCreatorTraining.fullTerminal(c,selected.job,PROFILE,signal))
            require(input.job==selected.job&&input.approval==selected.approval&&
                input.requestSha==selected.request&&input.checkpointSha==selected.checkpoint)
            NexusGenesisJobs.creatorStudy(input,signal)
        }
        signal.throwIfCanceled()
        require(latest(c)==selected)
        return proof
    }

    fun reopen(c: Context, selected: Selection, signal: CancellationSignal): Readback =
        integrated.learningLease(c, PROFILE) {
            signal.throwIfCanceled()
            val row = checkNotNull(integrated.acquisition(c, PROFILE))
            require(selection(row) == selected)
            val study=verifyAcquired(c,selected,signal)
            signal.throwIfCanceled()
            // Never prepare a new package or promote a trial on a read.
            val result = when {
                integrated.isCurrentCheckpoint(c, PROFILE, selected.checkpoint) -> {
                    val head = checkNotNull(integrated.current(c, PROFILE, signal))
                    require(!head.candidate && selection(integrated.evidence(c, head.binding)
                        .getJSONObject("journal")) == selected)
                    val general = integrated.generalUse(c, head, signal)
                    if (general.binding == head.binding)
                        Readback(study, "This checkpoint backs the current File Creator. Open it from Astra.")
                    else Readback(study, "This checkpoint is restricted to reviewed work. Other requests still use the previous File Creator.")
                }
                integrated.preparedTrial(c, PROFILE, row, signal) != null ->
                    Readback(study, "A signed trial is retained for comparison. It has not replaced the active File Creator.")
                integrated.operationalJournal(c, "E07") == null ->
                    Readback(study, "Prepare Writing to supply the request interpreter. You don’t need to repeat Creator learning.", true)
                else -> Readback(study, "No active edition or pending trial was verified for this checkpoint. Refresh File Creator in Astra to retry preparation.")
            }
            signal.throwIfCanceled()
            require(latest(c) == selected)
            result
        }
}
