package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import org.json.JSONObject
import java.io.File

/**
 * App-private selection for one verified owner Analysis edition. No artifact
 * filename, in-tree package or regular executable installation changes it.
 * The only promotion entry takes a separate, already reviewed receiver
 * approval; there is deliberately no built-in initial authority.
 */
internal object NexusCoreAnalysisSelection {
    private const val PREFS = "nexus-owner-core-analysis-v1"
    private const val SELECTED = "selected"
    private const val AUTHORITY = "authority"
    private const val MAX_GRANT = 192L * 1024
    private val p = NexusCorpusProtocol
    private val protocol = NexusCoreAnalysisContract

    data class Ref(val edition: String, val authority: Long) {
        init { require(p.sha.matches(edition) && authority > 0) }
    }
    sealed interface State {
        data object Unselected : State
        data class Held(val ref: Ref?) : State
        data class Selected(val ref: Ref) : State
    }

    private data class Opened(val ref: Ref, val grant: NexusCoreAnalysisContract.Grant, val file: File)
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun directory(c: Context): File = File(c.noBackupFilesDir, "nexus-core-analysis").absoluteFile.also {
        require(it.canonicalFile == it && (it.isDirectory || it.mkdirs() || it.isDirectory))
    }
    private fun target(dir: File, sha: String): File {
        require(p.sha.matches(sha))
        return File(dir, sha + ".asterion").also { require(it.canonicalFile == it) }
    }
    private fun parse(c: Context, raw: String, authority: Long): Pair<Ref, NexusCoreAnalysisContract.Grant> {
        val fields = NexusBaselineDocuments.parse(raw)
        require(fields.keys().asSequence().toSet() == setOf("edition", "grant", "grantSha", "reviewerSpkiSha"))
        val grant = NexusCoreAnalysisContract.Grant.reopen(fields.getString("grant"),
            NexusCoreAnalysisContract.Approval(fields.getString("grantSha"), fields.getString("reviewerSpkiSha"),
                c.packageName))
        require(fields.get("edition") == grant.pin.identity)
        return Ref(grant.pin.identity, authority) to grant
    }
    private fun opened(c: Context, raw: String, authority: Long): Opened {
        val (ref, grant) = verifiedConfig(c, raw, authority)
        val file = target(directory(c), grant.pin.packageSha)
        require(file.isFile && file.length() == grant.pin.packageBytes)
        return Opened(ref, grant, file)
    }
    private fun simpleState(c: Context): Map<String, *> = prefs(c).all
    private data class Cached(val raw:String, val authority:Long, val decoded:Pair<Ref,NexusCoreAnalysisContract.Grant>)
    @Volatile private var decoded: Cached? = null

    private fun verifiedConfig(c: Context, raw:String, authority:Long): Pair<Ref,NexusCoreAnalysisContract.Grant> {
        decoded?.takeIf { it.raw == raw && it.authority == authority }?.let { return it.decoded }
        return parse(c,raw,authority).also { decoded = Cached(raw,authority,it) }
    }

    /** Install only the same-process runtime port, never a choice or trust. */
    fun install(context:Context) {
        val c = context.applicationContext
        StandaloneRuntime.installOwnerArtworkAnalysis(object : CoreOwnerArtworkAnalysis {
            private fun appRef(ref:CoreOwnerArtworkAnalysis.Ref) = Ref(ref.edition,ref.authority)
            override fun selected(): CoreOwnerArtworkAnalysis.Selection = when(val value = state(c)) {
                State.Unselected -> CoreOwnerArtworkAnalysis.Selection.Unselected
                is State.Held -> CoreOwnerArtworkAnalysis.Selection.Held
                is State.Selected -> CoreOwnerArtworkAnalysis.Selection.Selected(
                    CoreOwnerArtworkAnalysis.Ref(value.ref.edition,value.ref.authority))
            }
            override fun verify(ref:CoreOwnerArtworkAnalysis.Ref, signal:CancellationSignal, current:()->Unit) {
                val live = liveSelection(c,appRef(ref))
                NexusCoreAnalysisNative.verify(c,live.file,live.grant,signal,current)
            }
            override fun analyze(ref:CoreOwnerArtworkAnalysis.Ref, original:CoreOwnerArtworkAnalysis.Original,
                                 signal:CancellationSignal, current:()->Unit):CoreOwnerArtworkAnalysis.Result {
                val value = analyse(c,appRef(ref),original.file,
                    NexusCoreAnalysisContract.Original(original.sha,original.bytes,original.mime),signal,current)
                return CoreOwnerArtworkAnalysis.Result(value.editionIdentity,value.sourceSha,value.receiptSha,
                    value.tags.map { CoreOwnerArtworkAnalysis.Tag(it.id,it.confidence) },value.aesthetic,value.abstained)
            }
        })
    }

    private fun liveSelection(c:Context, ref:Ref):Opened {
        val observed = simpleState(c)
        require(observed[AUTHORITY] == ref.authority)
        val raw = observed[SELECTED] as? String ?: error("No owner-approved Core Analysis edition.")
        return opened(c,raw,ref.authority).also { require(it.ref == ref) }
    }

    /** Do not treat unreadable/corrupt approval as absence: an unverified
     * selected owner edition must not silently fall through to WD ViT. */
    fun state(c: Context): State {
        val values = simpleState(c)
        if (!values.containsKey(SELECTED)) return State.Unselected
        val authority = values[AUTHORITY] as? Long ?: return State.Held(null)
        val row = values[SELECTED] as? String ?: return State.Held(null)
        val accepted = runCatching { opened(c,row,authority).ref }.getOrNull()
        return if (accepted == null) State.Held(null) else State.Selected(accepted)
    }

    /** The caller's separate owner receipt anchors the grant bytes and the
     * reviewer independently of the selected package. Staging and native
     * signature checks take place before the saved generation/authority CAS. */
    fun select(c: Context, packageUri: Uri, grantUri: Uri,
               approval: NexusCoreAnalysisContract.Approval, expectedGeneration: Long,
               expectedAuthority: Long, signal: CancellationSignal): Ref? {
        require(approval.receiver == c.packageName)
        require(!NexusNativeOutputGrant.overlaps(NexusNativeOutputGrant.identity(c, packageUri),
            NexusNativeOutputGrant.identity(c, grantUri))) { "Select the Analysis file and its separate approved grant." }
        val raw = NexusBaselineDocuments.read(c, grantUri, signal, MAX_GRANT)
        val grant = NexusCoreAnalysisContract.Grant.reopen(raw, approval)
        fun checkCurrent() {
            signal.throwIfCanceled()
            require(StandaloneRuntime.automationGeneration() == expectedGeneration &&
                ((simpleState(c)[AUTHORITY] as? Long) ?: 0L) == expectedAuthority) {
                "Core selection changed while the approved document was open."
            }
        }
        checkCurrent()
        val dir = directory(c)
        val file = target(dir, grant.pin.packageSha)
        NexusBaselineDocuments.stage(c, packageUri, dir, grant.pin.packageBytes, signal) { pending, digest, bytes ->
            checkCurrent()
            require(digest == grant.pin.packageSha && bytes == grant.pin.packageBytes)
            NexusCoreAnalysisNative.verify(c, pending, grant, signal, ::checkCurrent)
            file
        }
        // A prior retained file may have matched only the path test in
        // stage(); reopen the retained file before committing selection.
        NexusCoreAnalysisNative.verify(c, file, grant, signal, ::checkCurrent)
        val stored = JSONObject().put("edition", grant.pin.identity).put("grant", raw)
            .put("grantSha", approval.grantSha).put("reviewerSpkiSha", approval.reviewerSpkiSha).toString()
        var selection: Ref? = null
        StandaloneRuntime.finishAutomationControl(expectedGeneration) {
            signal.throwIfCanceled()
            val observed = simpleState(c)
            if (((observed[AUTHORITY] as? Long) ?: 0L) != expectedAuthority) return@finishAutomationControl
            val epoch = if (observed[SELECTED] == stored) expectedAuthority else Math.addExact(expectedAuthority, 1)
            if (observed[SELECTED] != stored)
                check(prefs(c).edit().putString(SELECTED,stored).putLong(AUTHORITY,epoch).commit())
            selection = Ref(grant.pin.identity, epoch)
        }
        if (selection != null) StandaloneRuntime.ownerArtworkAnalysisChoiceChanged()
        return selection
    }

    // Issued only by reopening a previously saved receiver decision. The
    // selected replacement bytes cannot supply a grant, reviewer, or edition.
    class RestoreTicket internal constructor(val ref:Ref, val generation:Long, internal val raw:String)

    fun restoreTicket(c:Context):RestoreTicket? {
        val values = simpleState(c)
        val raw = values[SELECTED] as? String ?: return null
        val authority = values[AUTHORITY] as? Long ?: return null
        val ref = runCatching { verifiedConfig(c,raw,authority).first }.getOrNull() ?: return null
        return RestoreTicket(ref,StandaloneRuntime.automationGeneration(),raw)
    }

    /** Restore only an app-private cached package. Never touch the selected
     * source document, change the approval, or reset the pass cursor. */
    fun restoreApprovedPackage(c:Context, uri:Uri, ticket:RestoreTicket, signal:CancellationSignal) {
        val (ref,grant) = verifiedConfig(c,ticket.raw,ticket.ref.authority)
        require(ref == ticket.ref && uri.scheme == "content")
        fun current() {
            signal.throwIfCanceled()
            val values = simpleState(c)
            check(StandaloneRuntime.automationGeneration() == ticket.generation &&
                values[AUTHORITY] == ref.authority && values[SELECTED] == ticket.raw) {
                "Core or its approved edition changed. Reopen Core before restoring."
            }
        }
        current()
        val dir = directory(c)
        val dest = target(dir,grant.pin.packageSha)
        NexusApprovedAnalysisCache.restore(dest,grant.pin.packageSha,grant.pin.packageBytes,
            read = { consume -> NexusBaselineDocuments.reading(c,uri,signal,consume) },
            current = ::current,
            verify = { pending -> NexusCoreAnalysisNative.verify(c,pending,grant,signal,::current) },
            publish = { swap -> StandaloneRuntime.finishAutomationControl(ticket.generation) {
                current()
                swap()
            } })
        StandaloneRuntime.ownerArtworkAnalysisChoiceChanged()
    }

    fun withdraw(c: Context, expected: Ref, expectedGeneration: Long): Boolean {
        var changed = false
        StandaloneRuntime.finishAutomationControl(expectedGeneration) {
            val values = simpleState(c)
            if (values[AUTHORITY] != expected.authority) return@finishAutomationControl
            val selected = values[SELECTED] as? String ?: return@finishAutomationControl
            if (runCatching { parse(c, selected, expected.authority).first }.getOrNull() != expected)
                return@finishAutomationControl
            check(prefs(c).edit().remove(SELECTED).putLong(AUTHORITY,Math.addExact(expected.authority,1)).commit())
            changed = true
        }
        if (changed) StandaloneRuntime.ownerArtworkAnalysisChoiceChanged()
        return changed
    }

    fun analyse(c: Context, pin: Ref, originalFile: File, original: NexusCoreAnalysisContract.Original,
                signal: CancellationSignal, current: () -> Unit): NexusCoreAnalysisContract.Result {
        val observed = simpleState(c)
        val raw = observed[SELECTED] as? String ?: error("No owner-approved Core Analysis edition.")
        check(observed[AUTHORITY] == pin.authority)
        val selected = opened(c,raw,pin.authority)
        check(selected.ref == pin)
        return NexusCoreAnalysisNative.analyse(c,selected.file,selected.grant,originalFile,original,signal) {
            current()
            val live = simpleState(c)
            check(live[AUTHORITY] == pin.authority && live[SELECTED] == raw) { "Core Analysis approval changed." }
        }
    }
}
