package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.Settings
import java.security.SecureRandom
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
    private const val REQUEST = "control-request"
    private const val READ_REQUEST = "control-read-request"
    private const val RECEIPT = "control-receipt"
    private val lock = Any()
    private val entropy = SecureRandom()
    private const val MAX_GRANT = 192L * 1024
    private val p = NexusCorpusProtocol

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
    private fun directory(c: Context): File = File(c.noBackupFilesDir.canonicalFile, "nexus-core-analysis").absoluteFile.also {
        require(it.canonicalFile == it && (it.isDirectory || it.mkdirs() || it.isDirectory))
    }
    private fun target(dir: File, sha: String): File {
        require(p.sha.matches(sha))
        return File(dir, sha + ".asterion").also { require(it.canonicalFile == it) }
    }
    @Volatile private var host: NexusCoreApproval.Receiver? = null
    // An APK update ends this process. Use the actual currently installed
    // signer, not a document's receiver claim or a hard-coded app variant.
    private fun receiver(c: Context): NexusCoreApproval.Receiver =
        host?.takeIf { it.pkg == c.packageName } ?: NexusPartnerBridge.embeddedOwner(c).let {
            NexusCoreApproval.Receiver(it.pkg,it.signer).also { signer -> host = signer }
        }

    private fun parse(c: Context, raw: String, authority: Long): Pair<Ref, NexusCoreAnalysisContract.Grant> {
        val fields = NexusBaselineDocuments.parse(raw)
        require(fields.keys().asSequence().toSet() ==
            setOf("edition", "grant", "grantSha", "reviewerSpkiSha", "receiverApkSigner", "approvalIssuer"))
        require(fields.get("receiverApkSigner") == receiver(c).signer &&
            fields.get("approvalIssuer") == NexusControlGrants.OWNER.signerSha256)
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
        NexusPreferenceEvidence.install(c)
        val nativeRecognition = NexusCoreRecognitionNative(c)
        StandaloneRuntime.installOwnerArtworkAnalysis(object : CoreOwnerArtworkAnalysis {
            private fun appRef(ref:CoreOwnerArtworkAnalysis.Ref) = Ref(ref.edition,ref.authority)
            override fun selected(): CoreOwnerArtworkAnalysis.Selection = when(val value = state(c)) {
                State.Unselected -> nativeRecognition.selection()
                is State.Held -> CoreOwnerArtworkAnalysis.Selection.Held
                is State.Selected -> CoreOwnerArtworkAnalysis.Selection.Selected(
                    CoreOwnerArtworkAnalysis.Ref(value.ref.edition,value.ref.authority))
            }
            override fun usesNativeRecognition(ref:CoreOwnerArtworkAnalysis.Ref):Boolean =
                state(c)==State.Unselected&&nativeRecognition.selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref)
            override fun recognitionRoster(ref:CoreOwnerArtworkAnalysis.Ref):String? =
                if(state(c)==State.Unselected)nativeRecognition.recognitionRoster(ref) else null
            override fun reviewedIdentities(ref:CoreOwnerArtworkAnalysis.Ref,values:List<String>):List<CoreOwnerArtworkAnalysis.CanonicalIdentity>? =
                if(state(c)==State.Unselected)nativeRecognition.reviewedIdentities(ref,values) else null
            override fun reviewedRating(ref:CoreOwnerArtworkAnalysis.Ref,term:String):String? =
                if(state(c)==State.Unselected)nativeRecognition.reviewedRating(ref,term) else null
            override fun routeCurrent(ref:CoreOwnerArtworkAnalysis.Ref,route:CoreOwnerArtworkAnalysis.NativeRoute):Boolean =
                state(c)==State.Unselected&&nativeRecognition.routeCurrent(ref,route)
            override fun verify(ref:CoreOwnerArtworkAnalysis.Ref, signal:CancellationSignal, current:()->Unit):Long {
                if(state(c)==State.Unselected)return nativeRecognition.verify(ref,signal,current)
                val live = liveSelection(c,appRef(ref))
                NexusCoreAnalysisNative.verify(c,live.file,live.grant,signal,current)
                return live.grant.maximumOriginalBytes
            }
            override fun recoverNativeLearning(ref:CoreOwnerArtworkAnalysis.Ref,retained:CoreOwnerArtworkAnalysis.RetainedLearning,
                                               signal:CancellationSignal,current:()->Unit):String? {
                if(state(c)!=State.Unselected)return null
                return nativeRecognition.recoverLearning(ref,retained,signal,current)
            }
            override fun analyze(ref:CoreOwnerArtworkAnalysis.Ref, original:CoreOwnerArtworkAnalysis.Original,
                                 signal:CancellationSignal, current:()->Unit):CoreOwnerArtworkAnalysis.Result {
                if(state(c)==State.Unselected)return nativeRecognition.analyze(ref,original,signal,current)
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
        val ref = runCatching { verifiedConfig(c,row,authority).first }.getOrNull() ?: return State.Held(null)
        return if (runCatching { opened(c,row,authority) }.getOrNull() == null) State.Held(ref) else State.Selected(ref)
    }

    data class LocalChoice(val state: State, val generation: Long, val authority: Long, val canWithdraw: Boolean)
    data class Screen(val choice: LocalChoice, val controlPeerPresent: Boolean, val canRequestReview: Boolean,
                      val request: NexusCoreApproval.Request?, val receipt: NexusCoreApproval.Receipt?,
                      val openedInControl: Boolean)
    private fun authority(values: Map<String, *>): Long? =
        if (values.containsKey(AUTHORITY)) (values[AUTHORITY] as? Long)?.takeIf { it >= 0 }
        else if (!values.containsKey(SELECTED)) 0L else null
    @Volatile private var bootAtProcessStart: Long? = null
    private fun boot(c: Context): Long = bootAtProcessStart ?: Settings.Global
        .getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1).toLong()
        .also { if (it >= 0) bootAtProcessStart = it }
    private fun request(values: Map<String, *>) = (values[REQUEST] as? String)?.let {
        NexusCoreApproval.Request.parse(NexusBaselineDocuments.parse(it))
    }
    private fun readRequest(values: Map<String, *>) = (values[READ_REQUEST] as? String)?.let {
        NexusCoreApproval.Request.parse(NexusBaselineDocuments.parse(it))
    }
    private fun receipt(values: Map<String, *>) = (values[RECEIPT] as? String)?.let {
        NexusCoreApproval.Receipt.parse(NexusBaselineDocuments.parse(it))
    }
    private fun recheck(c: Context, values: Map<String, *>, generation: Long, r: NexusCoreApproval.Request): Boolean =
        r.current(receiver(c), authority(values) ?: -1, generation, boot(c), SystemClock.elapsedRealtime())

    fun screen(c: Context): Screen {
        val generation = StandaloneRuntime.automationGeneration()
        val values = simpleState(c)
        val current = runCatching { request(values)?.takeIf { recheck(c, values, generation, it) } }.getOrNull()
        val arrived = runCatching { receipt(values)?.takeIf { it.request == current } }.getOrNull()
        val opened = current != null && runCatching { readRequest(values) == current }.getOrDefault(false)
        val epoch = authority(values)
        val peer = NexusControlCaller.approvedCorePeerInstalled(c)
        return Screen(LocalChoice(state(c),generation,epoch ?: -1,values.containsKey(SELECTED) && epoch != null),
            peer, peer && boot(c) >= 0, current, arrived, opened)
    }

    /** Local foreground only. Starting a review never changes an active pass. */
    fun requestControlApproval(c: Context, expected: LocalChoice): Boolean {
        require(NexusControlCaller.approvedCorePeerInstalled(c)) { "The authorized Asterion Control app is required." }
        val host = receiver(c)
        val bootCount = boot(c)
        require(bootCount >= 0)
        var accepted = false
        StandaloneRuntime.finishAutomationControl(expected.generation) {
            synchronized(lock) {
                val values = simpleState(c)
                if (authority(values) != expected.authority) return@synchronized
                val existing = runCatching { request(values) }.getOrNull()
                val now = SystemClock.elapsedRealtime()
                if (existing == null || !existing.current(host, expected.authority, expected.generation, bootCount, now)) {
                    val next = NexusCoreApproval.Request(p.hex(ByteArray(32).also(entropy::nextBytes)),
                        host, expected.generation, expected.authority, bootCount, now)
                    check(prefs(c).edit().putString(REQUEST, next.encode().toString()).remove(RECEIPT)
                        .remove(READ_REQUEST).commit())
                }
                accepted = true
            }
        }
        return accepted
    }

    /** Local exact-request cancellation also works after the approval expires. */
    fun cancelRequest(c: Context, expected: NexusCoreApproval.Request): Boolean = synchronized(lock) {
        if (request(simpleState(c)) != expected) false
        else prefs(c).edit().remove(REQUEST).remove(RECEIPT).remove(READ_REQUEST).commit()
    }

    /** The existing authenticated Binder read is the only evidence that Control
     * implements the request half of the exchange. This never approves anything. */
    fun controlRequest(c: Context, caller: ControlPrincipal): NexusCoreApproval.Request? {
        if (caller != NexusControlGrants.OWNER) return null
        val expected = request(simpleState(c)) ?: return null
        var opened: NexusCoreApproval.Request? = null
        StandaloneRuntime.finishAutomationControl(expected.generation) {
            synchronized(lock) {
                val values = simpleState(c)
                if (request(values) != expected || !recheck(c, values, expected.generation, expected)) return@synchronized
                if (runCatching { readRequest(values) }.getOrNull() != expected) {
                    // This is a display witness, never an input to receipt or selection admission.
                    prefs(c).edit().putString(READ_REQUEST, expected.encode().toString()).apply()
                }
                opened = expected
            }
        }
        return opened
    }

    /** Called only by the authenticated Control Binder method. The receipt is
     * independent of both SAF picks and cannot change the active selection. */
    fun returnControlReceipt(c: Context, caller: ControlPrincipal, supplied: NexusCoreApproval.Receipt): Boolean {
        if (caller != NexusControlGrants.OWNER || request(simpleState(c)) != supplied.request) return false
        var accepted = false
        val expected = supplied.request
        val host = receiver(c)
        val currentBoot = boot(c)
        StandaloneRuntime.finishAutomationControl(expected.generation) {
            synchronized(lock) {
                val values = simpleState(c)
                if (request(values) != expected || !expected.current(host, authority(values) ?: -1,
                        expected.generation, currentBoot, SystemClock.elapsedRealtime())) return@synchronized
                val old = receipt(values)
                if (old != null && old != supplied) return@synchronized // no edition swap after review
                accepted = old == supplied || prefs(c).edit().putString(RECEIPT, supplied.encode().toString()).commit()
            }
        }
        return accepted
    }

    /** Stage only after the independent receipt is live. Consume it atomically
     * with the owner choice and keep a same-grant cache refresh on the same pass. */
    fun select(c: Context, packageUri: Uri, grantUri: Uri, approvalReceipt: NexusCoreApproval.Receipt,
               signal: CancellationSignal): Ref? {
        val expected = approvalReceipt.request
        val approval = approvalReceipt.approval()
        val host = receiver(c)
        val currentBoot = boot(c)
        fun current(values: Map<String, *>, generation: Long): Boolean =
            request(values) == expected && receipt(values) == approvalReceipt &&
                expected.current(host, authority(values) ?: -1, generation, currentBoot, SystemClock.elapsedRealtime())
        fun checkCurrent() {
            signal.throwIfCanceled()
            check(current(simpleState(c), StandaloneRuntime.automationGeneration())) {
                "Core or the independent approval changed. Request a new review."
            }
        }
        checkCurrent()
        require(!NexusNativeOutputGrant.overlaps(NexusNativeOutputGrant.identity(c, packageUri),
            NexusNativeOutputGrant.identity(c, grantUri))) { "Select the Analysis file and its separate approved grant." }
        val raw = NexusBaselineDocuments.read(c, grantUri, signal, MAX_GRANT)
        val grant = NexusCoreAnalysisContract.Grant.reopen(raw, approval)
        checkCurrent()
        val dest = target(directory(c), grant.pin.packageSha)
        val stored = JSONObject().put("edition", grant.pin.identity).put("grant", raw)
            .put("grantSha", approval.grantSha).put("reviewerSpkiSha", approval.reviewerSpkiSha)
            .put("receiverApkSigner", expected.receiver.signer)
            .put("approvalIssuer", NexusControlGrants.OWNER.signerSha256).toString()
        var selection: Ref? = null
        NexusApprovedAnalysisCache.restore(dest, grant.pin.packageSha, grant.pin.packageBytes,
            read = { consume -> NexusBaselineDocuments.reading(c, packageUri, signal, consume) },
            current = ::checkCurrent,
            verify = { pending -> NexusCoreAnalysisNative.verify(c, pending, grant, signal, ::checkCurrent) },
            publish = { swap -> StandaloneRuntime.finishAutomationControl(expected.generation) {
                synchronized(lock) {
                    signal.throwIfCanceled()
                    val values = simpleState(c)
                    check(current(values, expected.generation)) { "Core or the independent approval changed." }
                    val epoch = if (values[SELECTED] == stored) expected.authority else Math.addExact(expected.authority, 1)
                    val chosen = Ref(grant.pin.identity, epoch)
                    swap() // already native-verified exact bytes; no provider I/O under the fence
                    val edit = prefs(c).edit().remove(REQUEST).remove(RECEIPT).remove(READ_REQUEST)
                    if (values[SELECTED] != stored) edit.putString(SELECTED, stored).putLong(AUTHORITY, epoch)
                    check(edit.commit()) { "Could not save your Core Analysis selection." }
                    selection = chosen
                }
            } })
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

    /** Unreadable/legacy approvals can also be explicitly removed. The saved
     * epoch is the choice identity and changes on every real mutation. */
    fun withdraw(c: Context, expected: LocalChoice): Boolean {
        if (!expected.canWithdraw) return false
        var changed = false
        StandaloneRuntime.finishAutomationControl(expected.generation) {
            synchronized(lock) {
                val values = simpleState(c)
                if (authority(values) != expected.authority || !values.containsKey(SELECTED)) return@synchronized
                check(prefs(c).edit().remove(SELECTED).remove(REQUEST).remove(RECEIPT).remove(READ_REQUEST)
                    .putLong(AUTHORITY,Math.addExact(expected.authority,1)).commit())
                changed = true
            }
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
