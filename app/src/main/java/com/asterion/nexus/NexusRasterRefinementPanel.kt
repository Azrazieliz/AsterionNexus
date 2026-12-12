package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.widget.Toast
import org.asterion.runtime.PackageView
import java.util.concurrent.ExecutorService

/**
 * Launched from the native pane's own PNG export action. That pane is modal,
 * so a button on the underlying workspace would never be reachable here.
 * Saving the chosen PNG always uses the runtime's original export callback.
 */
internal class NexusRasterRefinementPanel(
    private val activity: Activity,
    private val io: ExecutorService,
    private val surface: PackageView,
    private val session: NexusNativeDocumentSession,
    private val cohort: NexusRasterRefinement,
    private val present: () -> Boolean,
    private val choose: (Intent, Int) -> Unit,
    private val end: () -> Unit
) {
    companion object {
        const val SAVE_LIST = 825
        const val READ_REVIEW = 826
    }

    private val signal = CancellationSignal()
    private var dialog: AlertDialog? = null
    private var observation: NexusRasterRefinement.Report? = null
    private var pending: Int? = null

    fun close() {
        if (signal.isCanceled) return
        signal.cancel()
        dialog?.dismiss()
        dialog = null
        pending = null
        observation = null
        end()
    }

    private fun current(): Boolean = !signal.isCanceled && !activity.isFinishing && !activity.isDestroyed &&
        present() && runCatching {
            val visible = surface.retainedRefinementReviewCohort() ?: return@runCatching false
            NexusRasterRefinement.visible(session.inspection, visible) == cohort
        }.getOrDefault(false)

    private fun notifyAndClose(text: String) {
        if (signal.isCanceled) return
        close()
        if (!activity.isFinishing && !activity.isDestroyed) Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
    }

    private fun show(builder: AlertDialog.Builder) {
        dialog?.dismiss()
        dialog = builder.setOnCancelListener { close() }.show()
    }

    private fun <T> work(message: String, run: () -> T, done: (T) -> Unit) {
        if (!current()) { close(); return }
        show(AlertDialog.Builder(activity).setMessage(message).setNegativeButton("Stop") { _, _ -> close() })
        io.execute {
            val result = runCatching { signal.throwIfCanceled(); run() }
            activity.runOnUiThread {
                if (!current()) { close(); return@runOnUiThread }
                result.fold(onSuccess = done, onFailure = {
                    notifyAndClose("Couldn’t verify this exact comparison or document. The original is unchanged.")
                })
            }
        }
    }

    fun offer(name: String, savePng: () -> Unit) {
        show(AlertDialog.Builder(activity).setTitle("Retained image")
            .setMessage("Save " + name.take(120) + " or inspect the original and " +
                cohort.alternatives.size + " restoration options. Reviewing won’t save or replace the image.")
            .setNegativeButton("Cancel") { _, _ -> close() }
            .setPositiveButton("Save PNG") { _, _ ->
                val valid = current()
                close()
                if (valid) savePng()
            }
            .setNeutralButton("Compare") { _, _ ->
                work("Reopening the original and each restoration…", {
                    cohort.inspect(signal::throwIfCanceled, session.runtime::request)
                }) { report ->
                    observation = report
                    showComparison(report)
                }
            })
    }

    private fun showComparison(report: NexusRasterRefinement.Report) {
        val summary = buildString {
            append("Original · ").append(cohort.raw.sha.take(16)).append('\n')
            for ((i, member) in report.members.withIndex()) {
                append("Option ").append(i + 1).append(" · ").append(member.sha.take(16))
                if (member.sha == cohort.raw.sha) append(" · identical bytes")
                append('\n')
            }
            append("Canvas · ").append(report.canvas.joinToString(" × "))
            if (report.comparisonGrid != null) append(" · enlarged")
            append("\n\nSave the comparison list for independent review. It contains exact file and result IDs and hashes, not pixels or a quality score.")
            append("\n\nOnly an independently signed review can change the automatic choice. Manual choices and the original stay intact.")
        }
        show(AlertDialog.Builder(activity).setTitle("Restoration comparison").setMessage(summary)
            .setNegativeButton("Back") { _, _ -> close() }
            .setNeutralButton("Save list") { _, _ -> pick(SAVE_LIST) }
            .setPositiveButton("Check review") { _, _ -> pick(READ_REVIEW) })
    }

    private fun pick(code: Int) {
        if (!current() || pending != null) { close(); return }
        val intent = if (code == SAVE_LIST) Intent(Intent.ACTION_CREATE_DOCUMENT)
            .putExtra(Intent.EXTRA_TITLE, cohort.profile + "-comparison-" + cohort.raw.sha.take(12) + ".json")
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        else Intent(Intent.ACTION_OPEN_DOCUMENT)
        pending = code
        try {
            choose(intent.setType("application/json").addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), code)
        } catch (_: Exception) { notifyAndClose("Document selection is unavailable.") }
    }

    fun result(code: Int, result: Int, data: Intent?, granted: (Uri, Int, Int) -> Boolean,
               protected: List<Uri>, retainInput: (Uri) -> Unit) {
        if (pending != code) return
        pending = null
        val report = observation
        if (!current() || report == null || result != Activity.RESULT_OK) { close(); return }
        val uri = data?.data
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            (if (code == SAVE_LIST) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        if (uri == null || !granted(uri, data.flags, flags) || data.clipData?.let {
                it.itemCount != 1 || it.getItemAt(0).uri != uri
            } == true) {
            notifyAndClose("Choose one document with the required permission.")
            return
        }
        val app = activity.applicationContext
        if (code == SAVE_LIST) {
            work("Saving and reopening the comparison list…", {
                NexusBaselineDocuments.export(app, uri, protected, report.document, signal)
            }) { notifyAndClose("Comparison list saved and checked. No images were exported.") }
        } else {
            retainInput(uri)
            work("Reading the independent review…", {
                val text = NexusBaselineDocuments.read(app, uri, signal, report.maximumBytes)
                report.delivery(NexusBaselineDocuments.parse(text))
            }) { request ->
                // The original native pane verifies independent authority and
                // actual measured improvement. Queuing is never acceptance.
                val queued = runCatching { surface.applyAuthorizedRefinementReview(request) }.getOrDefault(false)
                notifyAndClose(if (queued) "Review submitted. See the native comparison for its decision."
                    else "Review not submitted. Reopen the exact comparison and try again.")
            }
        }
    }
}
