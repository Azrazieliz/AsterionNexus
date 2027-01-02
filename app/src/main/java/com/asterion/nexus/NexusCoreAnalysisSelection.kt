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
            override fun selected(): CoreOwnerArtworkAnalysis.Selection = nativeRecognition.selection()
            override fun usesNativeRecognition(ref:CoreOwnerArtworkAnalysis.Ref):Boolean =
                nativeRecognition.selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref)
            override fun ordinaryRasterAdmission(ref:CoreOwnerArtworkAnalysis.Ref,file:File,signal:CancellationSignal,current:()->Unit):
                CoreOwnerArtworkAnalysis.OrdinaryRasterAdmission? = nativeRecognition.ordinaryRasterAdmission(ref,file,signal,current)
            override fun recognitionRoster(ref:CoreOwnerArtworkAnalysis.Ref):String? = nativeRecognition.recognitionRoster(ref)
            override fun reviewedIdentities(ref:CoreOwnerArtworkAnalysis.Ref,values:List<String>):List<CoreOwnerArtworkAnalysis.CanonicalIdentity>? =
                nativeRecognition.reviewedIdentities(ref,values)
            override fun reviewedRating(ref:CoreOwnerArtworkAnalysis.Ref,term:String):String? = nativeRecognition.reviewedRating(ref,term)
            override fun reviewedField(ref:CoreOwnerArtworkAnalysis.Ref,term:String):CoreOwnerArtworkAnalysis.ReviewedField? =
                nativeRecognition.reviewedField(ref,term)

            override fun reviewSubjectFrame(ref:CoreOwnerArtworkAnalysis.Ref,retained:CoreOwnerArtworkAnalysis.RetainedLearning,
                                            index:Int,signal:CancellationSignal,current:()->Unit):IntArray? =
                nativeRecognition.reviewSubjectFrame(ref,retained,index,signal,current)

            override fun routeCurrent(ref:CoreOwnerArtworkAnalysis.Ref,route:CoreOwnerArtworkAnalysis.NativeRoute):Boolean =
                nativeRecognition.routeCurrent(ref,route)
            override fun verify(ref:CoreOwnerArtworkAnalysis.Ref, signal:CancellationSignal, current:()->Unit):Long =
                nativeRecognition.verify(ref,signal,current)
            override fun recoverNativeLearning(ref:CoreOwnerArtworkAnalysis.Ref,retained:CoreOwnerArtworkAnalysis.RetainedLearning,
                                               signal:CancellationSignal,current:()->Unit):String? =
                nativeRecognition.recoverLearning(ref,retained,signal,current)
            override fun analyze(ref:CoreOwnerArtworkAnalysis.Ref, original:CoreOwnerArtworkAnalysis.Original,
                                 signal:CancellationSignal, current:()->Unit):CoreOwnerArtworkAnalysis.Result =
                nativeRecognition.analyze(ref,original,signal,current)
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

    /** Saved historical approval bytes and metadata remain untouched.
     * The old chooser and approval exchange are retired; a signed current
     * E08 is selected by the native machinery, never by these endpoints. */
    fun screen(c:Context):Screen = Screen(LocalChoice(State.Unselected,StandaloneRuntime.automationGeneration(),0L,false),
        NexusControlCaller.approvedCorePeerInstalled(c),false,null,null,false)

    fun requestControlApproval(c:Context,expected:LocalChoice):Boolean=false
    fun cancelRequest(c:Context,expected:NexusCoreApproval.Request):Boolean=false
    fun controlRequest(c:Context,caller:ControlPrincipal):NexusCoreApproval.Request?=null
    fun returnControlReceipt(c:Context,caller:ControlPrincipal,supplied:NexusCoreApproval.Receipt):Boolean=false
    fun select(c:Context,packageUri:Uri,grantUri:Uri,approvalReceipt:NexusCoreApproval.Receipt,
               signal:CancellationSignal):Ref?=null

    class RestoreTicket internal constructor(val ref:Ref,val generation:Long,internal val raw:String)
    fun restoreTicket(c:Context):RestoreTicket?=null
    fun restoreApprovedPackage(c:Context,uri:Uri,ticket:RestoreTicket,signal:CancellationSignal):Unit =
        error("Legacy Analysis recovery is retired. E08 uses its current signed native edition.")
    fun withdraw(c:Context,expected:LocalChoice):Boolean=false
    fun analyse(c:Context,pin:Ref,originalFile:File,original:NexusCoreAnalysisContract.Original,
                signal:CancellationSignal,current:()->Unit):NexusCoreAnalysisContract.Result =
        error("Legacy Analysis execution is retired. E08 Identification owns recognition.")

}
