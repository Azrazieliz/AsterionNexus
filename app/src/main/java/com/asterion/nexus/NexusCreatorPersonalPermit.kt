package com.asterion.nexus

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.asterion.nexus.NexusCreatorLessonSet.Problem
import com.asterion.nexus.NexusCreatorPersonalLesson.Recipe
import com.asterion.nexus.NexusCreatorPersonalSource.Details
import com.asterion.nexus.NexusCreatorPersonalVault.Record
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Isolated per-use owner consent. Never an operator grant, issuer,
 * evaluator, native worker permission or a signing interface for JSON. */
internal object NexusCreatorPersonalPermit {
    private const val ALIAS="nexus.owner.creator-digital-motion.v1"
    private val p=NexusCorpusProtocol
    private val vault=NexusCreatorPersonalVault
    private val lesson=NexusCreatorPersonalLesson
    private val sources=NexusCreatorPersonalSource
    private fun store()=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized private fun owner(enroll:Boolean):ByteArray {
        if(enroll && !store().containsAlias(ALIAS)) {
            val params=KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0,KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore").apply {
                initialize(params)
                generateKeyPair()
            }
        }
        return store().getCertificate(ALIAS)?.publicKey?.encoded
            ?:throw Problem("The original phone approval key is unavailable. This lesson cannot be resumed.")
    }

    fun origin(c:Context):String {
        if(!NexusImprovementCampaign.personalCreatorAvailable(c))
            throw Problem("Finish the current Creator campaign before starting a personal motion lesson.")
        return NexusIntegratedExecutables.creatorPersonalOrigin(c)
    }

    fun requireOrigin(c:Context,r:Recipe) {
        if(r.origin!=origin(c))throw Problem("Creator has changed since this review. Reopen your lessons first.")
    }

    /** Metadata check inside the Creator admission lease. The signed
     * scope and current source bytes are verified separately on every use. */
    fun requireOwner(c:Context,record:Record) {
        current(record.recipe)
        require(vault.load(c,record.job)==record && NexusCreatorIntake.hash(owner(false))==record.owner)
    }

    private fun current(r:Recipe) {
        if(System.currentTimeMillis() !in r.start until r.end)
            throw Problem("This phone approval has expired. Review your originals for a new lesson.")
    }

    private class Confirmation(val signer:Signature,val prepared:NexusCreatorPersonalLesson.Prepared,
                               val publicKey:ByteArray,val recipe:Recipe)

    private suspend fun prompt(host:Activity,checked:Confirmation,signal:CancellationSignal):ByteArray {
        val cancel=CancellationSignal()
        try {
            return suspendCancellableCoroutine { result ->
                result.invokeOnCancellation { cancel.cancel() }
                signal.setOnCancelListener { cancel.cancel() }
                signal.throwIfCanceled()
                val dialog=BiometricPrompt.Builder(host)
                    .setTitle("Approve this Creator lesson")
                    .setSubtitle("Four marked frames and a sound excerpt")
                    .setDescription("Allow 16 private learning steps on this phone within 24 hours. No upload or independent approval.")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .setConfirmationRequired(true).build()
                dialog.authenticate(BiometricPrompt.CryptoObject(checked.signer),cancel,host.mainExecutor,
                    object:BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationError(errorCode:Int,errString:CharSequence) {
                            if(result.isActive)result.resumeWithException(Problem("Phone approval was not completed. No learning started."))
                        }
                        override fun onAuthenticationSucceeded(response:BiometricPrompt.AuthenticationResult) {
                            if(!result.isActive)return
                            try {
                                current(checked.recipe)
                                signal.throwIfCanceled()
                                val signer=checkNotNull(response.cryptoObject?.signature)
                                require(signer===checked.signer)
                                signer.update(p.utf8(checked.prepared.signed))
                                val signed=signer.sign()
                                signal.throwIfCanceled()
                                result.resume(signed)
                            } catch(failure:Exception) {
                                if(result.isActive)result.resumeWithException(failure)
                            }
                        }
                    })
            }
        } finally {
            signal.setOnCancelListener(null)
            cancel.cancel()
        }
    }

    /** Hash-only checks precede any teaching decode. An excluded document
     * contributes no path, preview, geometry, sound or teaching feature. */
    private fun preflight(c:Context,r:Recipe,signal:CancellationSignal) {
        current(r)
        requireOrigin(c,r)
        val train=r.roots.toSet()
        val held=setOf(r.reserved)
        NexusVisualLessonVault.enforceBoundaries(c,train,held,signal)
        vault.enforceBoundaries(c,train,held,signal)
    }

    /** Called only by the explicit confirmation button after a fresh review.
     * Signing the lesson does not run it. The foreground must still accept
     * the resulting signed scope and open the normal training lease. */
    suspend fun approve(host:Activity,proposed:Recipe,documents:List<Uri>,displayed:Details,
                        signal:CancellationSignal,beforePrompt:()->Unit):NexusCreatorForeground.Review {
        val c=host.applicationContext
        val recipe=Recipe.read(proposed.wire())
        val docs=documents.toList()
        val preview=Details(displayed.frames.map { it.copyOf() },displayed.samples.copyOf())
        val checked=withContext(Dispatchers.IO) {
            preflight(c,recipe,signal)
            if(c.getSystemService(KeyguardManager::class.java)?.isDeviceSecure!=true)
                throw Problem("Set a screen lock to approve a private Creator lesson. A fingerprint is not required.")
            if(!NexusCreatorTraining.fullAvailable("E09"))throw Problem("The native Creator runtime is unavailable.")
            val observed=sources.observe(c,docs,recipe,false,signal)
            if(!observed.matches(preview))throw Problem("A marked area or sound changed. Review these originals again.")
            val key=owner(true)
            val prepared=lesson.prepare(recipe,observed.frames,observed.samples,NexusCreatorIntake.hash(key))
            val signer=Signature.getInstance("SHA256withECDSA").apply {
                initSign(store().getKey(ALIAS,null) as PrivateKey)
            }
            Confirmation(signer,prepared,key,recipe)
        }
        signal.throwIfCanceled()
        beforePrompt()
        val signature=prompt(host,checked,signal)
        signal.throwIfCanceled()
        return withContext(Dispatchers.IO) {
            preflight(c,recipe,signal)
            val key=owner(false)
            require(key.contentEquals(checked.publicKey))
            val pin=NexusCreatorIntake.hash(key)
            val auth=NexusCreatorApproval.read(checked.prepared.envelope(key,signature),pin,System.currentTimeMillis())
            val intake=NexusCreatorIntake.inspect(checked.prepared.media,auth)
            require(intake.derivative=="K06" && auth.heldCount==1)
            NexusCreatorSpans.review(c,"E09",intake.job,recipe.maximum,signal)
            for(uri in docs) {
                signal.throwIfCanceled()
                require(NexusCreatorWriting.local(c,uri))
                NexusRetainedRead.retain(c,uri)
            }
            val retained=sources.observe(c,docs,recipe,true,signal)
            require(retained.matches(preview))
            val record=Record(intake.job,intake.binding,pin,auth.sheetSha,p.hex(signature),recipe,auth.roots.values.toList())
            current(recipe)
            requireOrigin(c,recipe)
            vault.retain(c,record,signal)
            signal.throwIfCanceled()
            NexusCreatorForeground.Review(pin,docs,auth,intake,personal=record)
        }
    }

    /** The independent owner pin comes from AndroidKeyStore, not from a
     * selected file or the operator-signed vault record. */
    fun reopen(c:Context,record:Record,documents:List<Uri>,signal:CancellationSignal)=
        remeasure(c,record,documents,signal,retained=true)

    private fun remeasure(c:Context,record:Record,documents:List<Uri>,signal:CancellationSignal,retained:Boolean):
        Pair<NexusCreatorApproval,List<NexusCreatorIntake.Source>> {
        signal.throwIfCanceled()
        require(record==vault.load(c,record.job))
        val r=record.recipe
        current(r)
        val key=owner(false)
        val pin=NexusCreatorIntake.hash(key)
        require(pin==record.owner)
        val data=sources.observe(c,documents,r,retained,signal)
        val measured=lesson.prepare(r,data.frames,data.samples,pin)
        val proof=ByteArray(record.proof.length/2) { i->record.proof.substring(2*i,2*i+2).toInt(16).toByte() }
        val envelope=measured.envelope(key,proof)
        val auth=NexusCreatorApproval.read(envelope,pin,System.currentTimeMillis())
        require(auth.sheetSha==record.sheet && auth.roots.values.toList()==record.roots &&
            auth.heldCount==1 && auth.maximumStorageBytes==r.maximum)
        signal.throwIfCanceled()
        return auth to measured.media
    }

    /** This suggestion is only for authoring another lesson. It neither
     * admits native work nor gates the reading of a saved owner approval. */
    internal fun freshAllowanceMiB(spendable:Long):Long? {
        if(spendable<NexusCreatorSpans.MIN_BYTES)return null
        return (spendable shr 22).coerceIn(NexusCreatorSpans.MIN_BYTES shr 20,256L)
    }

    /** Reopening an approval with existing read access does not enroll
     * a request. Count only retained files; new work still reserves its
     * full authorized capacity in the foreground runner. */
    internal fun checkSavedStorage(base:File,job:String,maximum:Long,witness:NexusCreatorResume.Witness?,
                                   signal:CancellationSignal?=null) {
        if(witness==null)NexusCreatorSpans.verifyRetained(base,job,maximum,signal)
        else witness.verifyRetained(base,job,maximum,signal)
    }

    fun restore(c:Context,job:String,source:NexusCreatorResume.Source,documents:List<Uri>,
                signal:CancellationSignal,witness:NexusCreatorResume.Witness?=null,
                recovery:NexusCreatorResume.Recovery?=null):NexusCreatorForeground.Review {
        val record=vault.load(c,job)
        require(record.owner==source.owner && record.binding==source.binding && record.sheet==source.sheet &&
            source.documents==record.recipe.addresses)
        preflight(c,record.recipe,signal)
        val base=c.noBackupFilesDir.canonicalFile
        val maximum=record.recipe.maximum
        if(recovery!=null) {
            recovery.requireExact(job,source,witness)
            // Rebuild every measured input and authenticate its original
            // phone approval before taking even one new durable grant.
            val (temporary,media)=remeasure(c,record,documents,signal,retained=false)
            val measured=NexusCreatorIntake.inspect(media,temporary)
            require(measured.job==job && measured.binding==record.binding && measured.derivative=="K06")
            // This branch may make picked access durable. Do not change
            // any precondition for an unstarted lesson's explicit regrant.
            if(witness==null)NexusCreatorSpans.review(c,"E09",job,maximum,signal)
            else checkSavedStorage(base,job,maximum,witness,signal)
            preflight(c,record.recipe,signal)
            val current=if(witness==null)NexusCreatorResume.available(c) else NexusCreatorResume.availableWhileLeased(c)
            require(witness?.address==current)
            if(witness==null)require(vault.latest(c,record.recipe.origin,signal)==record)
            recovery.retain(c,documents,signal)
        }
        val (approval,inputs)=reopen(c,record,documents,signal)
        val pin=NexusCreatorIntake.inspect(inputs,approval)
        require(pin.job==job && pin.binding==record.binding && pin.derivative=="K06")
        checkSavedStorage(base,job,maximum,witness,signal)
        current(record.recipe)
        return NexusCreatorForeground.Review(record.owner,documents,approval,pin,witness,record)
    }
}
