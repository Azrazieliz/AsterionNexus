package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import com.asterion.nexus.NexusVisualLesson.Frozen
import com.asterion.nexus.NexusVisualLesson.Problem
import com.asterion.nexus.NexusVisualLesson.Recipe
import com.asterion.nexus.NexusVisualLessonPermit.Approved
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Signed local pointers for the existing immutable training journal. Not
 * another job queue. Opening one does not authorize an update. A completed
 * pointer keeps only the exclusion commitments, not the user's location.
 */
internal object NexusVisualLessonVault {
    private const val SCHEMA = "nexus.owned-visual-exclusions/1"
    private val p = NexusCorpusProtocol
    private val busy = AtomicBoolean(false)
    private fun root(c: Context) = File(c.noBackupFilesDir.canonicalFile, "owned-visual-lessons-v1").also {
        require(it.canonicalFile == it && (it.isDirectory || it.mkdirs() || it.isDirectory))
    }
    private fun file(dir: File, id: String): AtomicFile {
        require(p.uuid.matches(id))
        val target = File(dir, "$id.json")
        for (f in listOf(target, File(target.path + ".bak"), File(target.path + ".new")))
            require(f.canonicalFile == f && (!f.exists() || Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS)))
        return AtomicFile(target)
    }
    private fun <T> locked(c: Context, use: (File) -> T): T {
        val dir = root(c)
        val lock = File(dir, "evidence.lock")
        require(lock.canonicalFile == lock)
        if (!busy.compareAndSet(false, true)) throw NexusLessonCustody.Busy()
        try {
            return RandomAccessFile(lock, "rw").use { handle ->
                val lease = try { handle.channel.tryLock() } catch (_: java.nio.channels.OverlappingFileLockException) { null }
                if (lease == null) throw NexusLessonCustody.Busy()
                lease.use { use(dir) }
            }
        } finally { busy.set(false) }
    }

    private fun read(dir: File, job: String): JSONObject {
        val row = checkNotNull(NexusPhoneReview.load(file(dir, job)))
        require(row.getString("schema") == SCHEMA && row.getString("job") == job)
        return row
    }
    private fun write(dir: File, row: JSONObject) {
        val job = row.getString("job")
        if (NexusPhoneBudget.spendable(dir) < p.utf8(row.toString()).size * 2L + 4096L)
            throw NexusCreatorSpans.StorageUnavailable()
        // The standard private operator envelope protects disk integrity
        // only. Reopening also requires the separate per-use owner signature.
        NexusPhoneReview.save(file(dir, job), row)
        require(p.same(row, read(dir, job)))
    }
    private fun each(dir: File, signal: CancellationSignal, visit: (JSONObject) -> Unit) {
        Files.newDirectoryStream(dir.toPath()).use { paths ->
            for (path in paths) {
                signal.throwIfCanceled()
                val name = path.fileName.toString()
                if (name.endsWith(".json") || name.endsWith(".json.bak"))
                    visit(read(dir, name.removeSuffix(".bak").removeSuffix(".json")))
            }
        }
    }

    private fun JSONArray.texts() = (0 until length()).map { getString(it) }
    private fun JSONArray.rows() = (0 until length()).map { getJSONObject(it) }

    /** Where a manual import or prior comparison supplies a usable history,
     * enforce its actual boundaries as well as the local declaration. */
    private fun existing(c: Context, study: Set<String>, held: Set<String>, signal: CancellationSignal,
                         recipe: Recipe? = null, imported: NexusLessonCustody.Imported? = null) {
        require(recipe == null || imported == null)
        fun overlaps(row: JSONObject, pins: Set<String>) = row.getString("sha256") in pins ||
            row.getJSONArray("lineage").texts().any { it in pins } ||
            (imported != null && listOf("source", "identity", "work").any { row.getString(it) in pins })
        fun deny() : Nothing = throw Problem("An original overlaps earlier learning or review. Choose separate, previously unused originals.",exactBoundaryConflict=true)
        if (NexusLibraryLearningApproval.containsAnyTeachingSha(c, held, signal)) deny()
        val store = NexusIntegratedExecutables
        for (mode in NexusVisualIntake.Profile.entries) {
            signal.throwIfCanceled()
            val acquired = store.acquisition(c, mode.code)
            if (acquired != null) acquired.optString("visualScope").takeIf { it.isNotBlank() }?.let { raw ->
                require(p.digest(raw) == acquired.getString("approvalBinding"))
                val scope = JSONObject(raw)
                for (row in scope.getJSONArray("heldOut").rows())
                    if (overlaps(row, study)) deny()
                for (row in scope.getJSONArray("selection").rows())
                    if (overlaps(row, held)) deny()
            }
            val suite = store.imageReview(c, mode.code)
            val same = recipe?.profile == mode || imported?.profile == mode.code
            // A signed work/group/ancestor can veto reuse, never stand in
            // for the PNG named by a frozen comparison. Historical cases
            // keep their prior purposes and do not count as novel.
            val frozen = when {
                !same -> null
                imported != null -> Frozen.capture(suite, imported.directReferences)
                else -> recipe?.frozen
            }
            if (suite == null) {
                if (frozen != null) throw Problem("The frozen comparison is unavailable. Check the saved references.")
                continue
            }
            comparison(suite, study, held, same, frozen)
        }
    }

    /** An unmeasured *reservation* is not a completed review. The existing
     * comparison requires the exact prospective references in this profile's
     * signed held-out list. No pixel, prompt or reviewer decision is returned
     * to the producer. Never re-label a measured case as a new original. */
    internal fun comparison(suite: JSONObject, study: Set<String>, held: Set<String>, same: Boolean,
                            frozen: Frozen? = null) {
        if (frozen != null && (!same || Frozen.capture(suite, held) != frozen))
            throw Problem("The frozen comparison changed. Review its references and select the reserve again.")
        val previous = frozen?.previous.orEmpty().toSet()
        val used = suite.optJSONArray("used")?.texts().orEmpty().toSet()
        val cases = suite.getJSONArray("cases")
        val protected = suite.optInt("protectedCases")
        require(protected in 0..cases.length())
        if (study.any { it in used } || held.any { it in used && it !in previous })
            throw Problem("An original has already been measured. Don’t use it as a new example or reserve.",exactBoundaryConflict=true)
        for (i in 0 until cases.length()) {
            val sha = cases.getJSONObject(i).getString("sha256")
            if (sha in study || (sha in held && (!same || (i < protected && sha !in previous))))
                throw Problem("This picture belongs to an independent review. Choose a separate, unused original.",exactBoundaryConflict=true)
            if (same && suite.optBoolean("automatic") && sha !in held)
                throw Problem("Include every frozen comparison reference in the reserve for this lesson.")
        }
    }

    /** Called inside the existing run's identity transition. A newer set
     * must not replace the set the owner saw before giving approval. */
    fun requireFrozen(c: Context, recipe: Recipe) {
        val frozen = recipe.frozen ?: return
        val suite = NexusIntegratedExecutables.imageReview(c, recipe.profile.code)
        if (Frozen.capture(suite, recipe.reserved.toSet()) != frozen)
            throw Problem("The approved comparison changed. Restore it before continuing this lesson.")
    }

    private fun disjoint(dir: File, study: Set<String>, held: Set<String>, signal: CancellationSignal,
                         input: NexusVisualRights.Open? = null, frozen: Frozen? = null) {
        val missing = frozen?.previous.orEmpty().toMutableSet()
        val owner = input?.let { NexusVisualRights.hash(it.owner) }
        each(dir, signal) { record ->
            val reserved = record.getJSONArray("reserved").texts()
            if (reserved.any { it in study })
                throw Problem("This original was reserved for checking results. Choose a different learning image.",exactBoundaryConflict=true)
            if (record.getJSONArray("study").texts().any { it in held })
                throw Problem("A reserved original was previously selected for learning. Choose a different reserve.",exactBoundaryConflict=true)
            // The present job cannot vouch for itself. Require an earlier
            // signed, same-profile phone exclusion under this same owner.
            if (missing.isNotEmpty() && input != null && record.getString("job") != input.pin.job &&
                record.getString("profile") == input.selection.profile.code && record.optString("trusted") == owner)
                missing.removeAll(reserved.toSet())
        }
        if (missing.isNotEmpty())
            throw Problem("A retained reference can’t be traced to this phone’s earlier lessons. Use the original signed import in Advanced.")
    }

    /** Shared with other owner-authored lessons. Only commitments enter;
     * nothing about another lesson's locations, cases or scores leaves. */
    internal fun enforceBoundaries(c: Context, train: Set<String>, held: Set<String>, signal: CancellationSignal) {
        signal.throwIfCanceled()
        require(train.none { it in held } && (train + held).all { p.sha.matches(it) && it.any { ch -> ch != '0' } })
        existing(c, train, held, signal)
        locked(c) { dir -> disjoint(dir, train, held, signal) }
        signal.throwIfCanceled()
    }

    /** Exact negative study commitments for reusable ordinary E08 models.
     * This is the train-only case of enforceBoundaries: no held material is
     * being enrolled here. Traverse the same actual acquisition/Review
     * state and committed vault records once, not once per Library source.
     * A caller may use this set only as exclusions, never as permission to
     * acquire, process or disclose an unrelated original. */
    internal fun ordinaryStudyExclusions(c:Context,signal:CancellationSignal):Set<String>{
        val denied=hashSetOf<String>();val store=NexusIntegratedExecutables
        for(mode in NexusVisualIntake.Profile.entries){
            signal.throwIfCanceled()
            store.acquisition(c,mode.code)?.let{acquired->
                acquired.optString("visualScope").takeIf{it.isNotBlank()}?.let{raw->
                    require(p.digest(raw)==acquired.getString("approvalBinding"))
                    for(row in JSONObject(raw).getJSONArray("heldOut").rows()){
                        denied.add(row.getString("sha256"));denied.addAll(row.getJSONArray("lineage").texts())
                    }
                }
            }
            store.imageReview(c,mode.code)?.let{suite->
                denied.addAll(suite.optJSONArray("used")?.texts().orEmpty())
                val cases=suite.getJSONArray("cases");require(suite.optInt("protectedCases") in 0..cases.length())
                for(row in cases.rows())denied.add(row.getString("sha256"))
            }
        }
        locked(c){dir->each(dir,signal){record->denied.addAll(record.getJSONArray("reserved").texts())}}
        signal.throwIfCanceled();return denied.filterTo(hashSetOf(),p.sha::matches)
    }

    private fun creator(c: Context, study: Set<String>, held: Set<String>, signal: CancellationSignal) {
        try {
            NexusCreatorPersonalVault.enforceBoundaries(c, study, held, signal)
        } catch (_: NexusCreatorLessonSet.Problem) {
            throw Problem("Creator couldn’t confirm these originals are separate. Check for a reserved work or an active save.")
        }
    }

    fun allowPreview(c: Context, sha: String, signal: CancellationSignal) {
        val chosen = setOf(sha)
        creator(c, chosen, emptySet(), signal)
        enforceBoundaries(c, chosen, emptySet(), signal)
    }

    private fun study(input: NexusVisualRights.Open, recipe: Recipe) =
        input.selection.originals.map { it.provenance.sha256 }.toSet() + recipe.original

    fun admit(c: Context, input: NexusVisualRights.Open, recipe: Recipe, signal: CancellationSignal,
              newApproval: Boolean = false) {
        val enrolled = study(input, recipe)
        val held = recipe.reserved.toSet()
        creator(c, enrolled, held, signal)
        existing(c, enrolled, held, signal, recipe)
        locked(c) { dir ->
            disjoint(dir, enrolled, held, signal, input, recipe.frozen)
            // Handles a process interruption or a storage error *after*
            // the atomic rename. Never re-prompt for an existing job.
            if (newApproval) NexusPhoneReview.load(file(dir, input.pin.job))?.let { row ->
                require(row.getString("schema") == SCHEMA && row.getString("job") == input.pin.job &&
                    row.getString("binding") == input.pin.binding && row.getString("profile") == recipe.profile.code)
                if (row.has("active"))
                    throw Problem("This approval was already saved. Close the review and open the paused lesson to resume.")
                throw Problem("This lesson is already closed. Check Results before creating a new review.")
            }
        }
    }

    /** Refuse a known conflict before replacing a paused-job pointer,
     * claiming a campaign job or signing a future request. No enrollment. */
    internal fun preflightImport(c: Context, intake: NexusForegroundIntake, signal: CancellationSignal) =
        checkImport(c, intake, signal, commit = false)

    /** Only after full admission and a fresh signature/byte recheck.
     * Never enroll during inspection, projection or browsing. */
    internal fun enrollImport(c: Context, intake: NexusForegroundIntake, signal: CancellationSignal) =
        checkImport(c, intake, signal, commit = true)

    /** The same index as private lessons closes the reverse-order race.
     * An imported row never has `active` or `trusted`: it cannot reopen a
     * personal lesson or vouch for a previously measured phone reference. */
    private fun checkImport(c: Context, intake: NexusForegroundIntake, signal: CancellationSignal, commit: Boolean) {
        val pins = when (intake) {
            is NexusVisualForeground -> if (intake.imported)
                NexusLessonCustody.Imported.visual(intake.profile, intake.binding, intake.approvalScope) else return
            is NexusCreatorForeground -> if (intake.personal == null)
                NexusLessonCustody.Imported.creator(intake.approval) else return
            else -> return
        }
        signal.throwIfCanceled()
        // The commit path just performed authorize() in advanceFull.
        // On preflight verify the input again before consulting custody.
        if (!commit) intake.recheck(c, signal)
        require(pins.profile == intake.profile && p.uuid.matches(intake.job) && p.sha.matches(intake.binding))
        val row = JSONObject().put("schema", SCHEMA).put("origin", "signed-import")
            .put("profile", intake.profile).put("job", intake.job).put("binding", intake.binding)
            .put("study", JSONArray(pins.study.sorted())).put("reserved", JSONArray(pins.reserved.sorted()))
        if(commit)NexusE08PersonalBridge.recordProtected(c,pins.reserved,
            p.digest("signed-visual-import:"+intake.job+":"+intake.binding),confirmed=false)
        try {
            fun inspect() {
                creator(c, pins.study, pins.reserved, signal)
                existing(c, pins.study, pins.reserved, signal, imported = pins)
                locked(c) { dir ->
                    disjoint(dir, pins.study, pins.reserved, signal)
                    val prior = NexusPhoneReview.load(file(dir, intake.job))
                    signal.throwIfCanceled()
                    require(pins.current(System.currentTimeMillis()))
                    if (prior != null) require(p.same(prior, row))
                    else if (commit) write(dir, row)
                    Unit
                }
            }
            if (commit) NexusLessonCustody.enroll(c, signal, ::inspect) else inspect()
        } catch (e: Problem) {
            if (intake is NexusCreatorForeground)
                throw NexusCreatorLessonSet.Problem("These signed lessons could not be separated from protected originals. Check the selection and any active save.")
            throw e
        } catch (e: NexusLessonCustody.Busy) {
            if (intake is NexusCreatorForeground) throw NexusCreatorLessonSet.Problem(checkNotNull(e.message))
            throw e
        }
        if(commit)NexusE08PersonalBridge.recordProtected(c,pins.reserved,
            p.digest("signed-visual-import:"+intake.job+":"+intake.binding))
        signal.throwIfCanceled()
    }

    fun keep(c: Context, approval: Approved, input: NexusVisualRights.Open, signal: CancellationSignal) {
        val recipe = approval.recipe
        require(input.pin.job == approval.job && input.pin.binding == approval.binding && input.roster == approval.roster)
        require(NexusVisualRights.hash(input.owner) == approval.trusted && input.selection.profile == recipe.profile)
        val enrolled = study(input, recipe)
        val held = recipe.reserved.toSet()
        NexusE08PersonalBridge.recordProtected(c,held,p.digest("signed-visual-holdout:"+approval.job+":"+approval.binding),confirmed=false)
        NexusLessonCustody.enroll(c, signal) {
            // The Creator vault is always released before opening ours.
            creator(c, enrolled, held, signal)
            existing(c, enrolled, held, signal, recipe)
            locked(c) { dir ->
                disjoint(dir, enrolled, held, signal, input, recipe.frozen)
                require(NexusPhoneReview.load(file(dir, approval.job)) == null)
                signal.throwIfCanceled()
                val row = JSONObject().put("schema", SCHEMA).put("profile", approval.profile).put("job", approval.job)
                    .put("trusted", approval.trusted)
                    .put("binding", approval.binding).put("study", JSONArray(enrolled.sorted()))
                    .put("reserved", JSONArray(recipe.reserved)).put("active", approval.record())
                approval.requireCurrentWindow(System.currentTimeMillis())
                write(dir, row)
            }
        }
        NexusE08PersonalBridge.recordProtected(c,held,p.digest("signed-visual-holdout:"+approval.job+":"+approval.binding))
    }

    fun load(c: Context, locator: JSONObject): Approved = locked(c) { dir ->
        val row = read(dir, locator.getString("job"))
        val saved = Approved.read(row.getJSONObject("active"))
        require(p.same(saved.locator(), locator) && saved.binding == row.getString("binding"))
        saved
    }

    data class Cursor(val start: Long, val job: String) : Comparable<Cursor> {
        override fun compareTo(other: Cursor) = compareValuesBy(this, other, Cursor::start, Cursor::job)
    }
    class Page(val saved: Approved, val older: Boolean) {
        val cursor = Cursor(saved.recipe.start, saved.job)
    }

    /** A navigation veto only: do not replay the same recorded job.
     * Results reopens the actual journal and makes its own decision. */
    internal fun recorded(saved: Approved, index: JSONObject?): Boolean =
        index != null && index.optString("profile") == saved.profile && index.optString("job") == saved.job &&
            index.optString("approvalBinding") == saved.binding && index.opt("complete") == true

    /** Return one pending lesson at a time, never an unbounded roster.
     * The exact job breaks timestamp ties and prevents one paused job from
     * hiding another. Browsing never opens original images or trains. */
    fun page(c: Context, profile: String, signal: CancellationSignal, before: Cursor?): Page? {
        val now = System.currentTimeMillis()
        val completed = NexusIntegratedExecutables.acquisition(c, profile)
        return locked(c) { dir ->
            var last: Page? = null
            each(dir, signal) { row ->
                if (row.getString("profile") == profile && row.has("active")) {
                    val saved = Approved.read(row.getJSONObject("active"))
                    require(saved.profile == profile && saved.binding == row.getString("binding") &&
                        saved.job == row.getString("job"))
                    if (saved.recipe.expires <= now || recorded(saved, completed)) {
                        signal.throwIfCanceled()
                        row.remove("active")
                        write(dir, row)
                    } else if (saved.recipe.current(now)) {
                        val cursor = Cursor(saved.recipe.start, saved.job)
                        val prior = last
                        if (before == null || cursor < before) {
                            if (prior == null) last = Page(saved, false)
                            else if (cursor > prior.cursor) last = Page(saved, true)
                            else if (cursor < prior.cursor && !prior.older) last = Page(prior.saved, true)
                        }
                    }
                }
            }
            signal.throwIfCanceled()
            last
        }
    }

    fun finished(c: Context, saved: Approved) = locked(c) { dir ->
        val row = read(dir, saved.job)
        if (row.has("active")) {
            require(p.same(row.getJSONObject("active"), saved.record()))
            row.remove("active")
            write(dir, row)
        }
    }
}
