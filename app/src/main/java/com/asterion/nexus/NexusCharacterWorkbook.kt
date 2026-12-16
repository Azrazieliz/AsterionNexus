package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import com.ailm.android.runtime.CharacterWorkbookReview
import com.ailm.android.runtime.StandaloneRuntime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One transient picker grant and one explicit approval. Only an interruption
 * marker survives process death, never rows, grants or an instruction to write. */
internal class NexusCharacterWorkbook : ViewModel() {
    sealed interface Step
    class Picking : Step
    class Reading : Step {
        val signal = CancellationSignal()
        var task: Job? = null
    }
    class Review(val workbook: CharacterWorkbookReview) : Step
    class Saving : Step
    enum class Action { CHOOSE, TAXONOMY, K07, CLOSE }
    class Notice(val title: String, val detail: String, val action: Action = Action.CLOSE) : Step

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val current = MutableStateFlow<Step?>(null)
    val state: StateFlow<Step?> get() = current
    private var attached = false

    @Synchronized fun attach(interrupted: Boolean) {
        if (attached) return
        attached = true
        if (interrupted) current.value = unknown()
    }

    @Synchronized fun pick(): Boolean = attached && current.compareAndSet(null, Picking())

    @Synchronized fun pickerUnavailable() {
        if (current.value is Picking) current.value = Notice("Picker unavailable",
            "Android couldn’t open the file picker. Nothing was imported.", Action.CHOOSE)
    }

    @Synchronized fun selected(context: Context, uri: Uri?) {
        if (!attached || current.value !is Picking) return
        if (uri == null) {
            current.value = null
            return
        }
        val app = context.applicationContext
        val reading = Reading()
        current.value = reading
        reading.task = io.launch {
            val result = try {
                runInterruptible { inspect(app, uri, reading.signal) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                invalid("Access expired. Choose the workbook again.")
            } catch (error: Exception) {
                // Never echo arbitrary provider exceptions, XML content or paths.
                invalid(when (error.message) {
                    "Character worksheet contains formulas", "Character worksheet contains cell errors" ->
                        "Save a copy of Characters with values only, without formulas or cell errors."
                    "Select a visible Characters worksheet" -> "Make the Characters worksheet visible, then save a copy."
                    "Knowledge source size limit" -> "Choose a workbook or checkpoint up to 24 MiB."
                    "Unrecognized Characters worksheet headings" ->
                        "Use the Characters headings: Character_ID, Series_Code, Name, Aliases, Type, Parent_ID, Validation."
                    else -> "Choose one XLSX or a ZIP with one XLSX. Check the Characters sheet, unique headers and IDs, series, parents and validation flags."
                })
            }
            current.compareAndSet(reading, result)
        }
    }

    private fun inspect(app: Context, uri: Uri, signal: CancellationSignal): Step {
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
        val resolver = app.contentResolver
        val name = checkNotNull(resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
            null, null, null, signal)).use { cursor ->
            check(cursor.moveToFirst())
            val label = checkNotNull(cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            check(!cursor.moveToNext() && NexusLocalFile.safeName(label))
            label
        }
        // Leave room for the derived source suffix and collision digest.
        if (name.length > 200) return invalid("Shorten the workbook name to 200 characters or fewer.")
        val fd = checkNotNull(resolver.openFileDescriptor(uri, "r", signal))
        val rows = ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
            signal.throwIfCanceled()
            NexusSpreadsheet.characterRows(input)
        }
        signal.throwIfCanceled()
        val snapshot = try {
            CharacterWorkbookReview.inspect(name, rows)
        } catch (badRow: IllegalArgumentException) {
            // Generated locally by the schema validator, never a provider error.
            return invalid(badRow.message?.take(160) ?: "Check character identifiers, headings and relationships.")
        }
        return Review(snapshot)
    }

    @Synchronized fun approve(context: Context, review: Review) {
        val saving = Saving()
        if (!attached || !current.compareAndSet(review, saving)) return
        val app = context.applicationContext
        io.launch {
            val result = try {
                StandaloneRuntime.initialize(app)
                val results = StandaloneRuntime.importCharacterWorkbook(review.workbook)
                val fusionReady = results.size == 1 && results.first()["ok"] == true &&
                    runCatching { StandaloneRuntime.healthStatus()["status"] == "ok" }.getOrDefault(false)
                receipt(results, review.workbook.entries.size, fusionReady)
            } catch (_: Exception) {
                unknown()
            }
            current.compareAndSet(saving, result)
        }
    }

    @Synchronized fun dismiss(step: Step): Boolean {
        if (step is Saving || !current.compareAndSet(step, null)) return false
        if (step is Reading) {
            step.task?.cancel()
            step.signal.cancel()
        }
        return true
    }

    @Synchronized fun supersede() {
        current.value?.let { if (it !is Notice) dismiss(it) }
    }

    @Synchronized override fun onCleared() {
        attached = false
        current.value?.let { dismiss(it) }
        io.cancel()
    }

    companion object {
        private fun invalid(detail: String) = Notice("Nothing imported", detail, Action.CHOOSE)
        private fun unknown() = Notice("Import not confirmed",
            "Check Fusion knowledge before trying again. An approved merge may already be saved. Nexus won’t replay it.")

        fun receipt(results: List<Map<String, Any>>, expected: Int, fusionReady: Boolean): Notice {
            val first = results.firstOrNull() ?: return unknown()
            if (first["ok"] == false && results.size == 1) {
                return if (first["status"] == "blocked") Notice("Read-only references",
                    "K07 protects these records. Nothing was imported. Open K07 migration and status to review the active authority.",
                    Action.K07)
                else invalid("Check that all series, features and parent IDs exist, and that your phone has free storage.")
            }
            if (first["ok"] != true) return unknown()
            val added = first["characters_imported"] as? Int ?: return unknown()
            val kept = first["characters_preserved"] as? Int ?: return unknown()
            val conflicts = first["character_conflicts_review"] as? Int ?: return unknown()
            if (expected <= 0 || first["character_entries"] != expected || added !in 0..expected ||
                kept != expected - added || conflicts !in 0..kept) return unknown()
            val totals = "Added: $added · Existing IDs kept: $kept." +
                (if (conflicts > 0) " Kept existing values on $conflicts conflicting records." else "")
            if (results.size != 1 || !fusionReady) return Notice("Saved · Check Fusion",
                "$totals\n\nThe reference merge is saved, but Fusion isn’t ready yet. Don’t import again. Check Taxonomy and use Retry category preparation if offered.",
                Action.TAXONOMY)
            return Notice("Character references saved", totals)
        }
    }
}
