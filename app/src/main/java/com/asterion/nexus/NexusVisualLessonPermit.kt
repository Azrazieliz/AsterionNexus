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
import android.util.Base64
import com.asterion.nexus.NexusVisualLesson.Problem
import com.asterion.nexus.NexusVisualLesson.Recipe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * This key can attest only to a personal, owner-authored visual lesson.
 * Neither imported rosters nor a caller-provided string can reach sign().
 * It is NOT the operator, issuer, native journal or evaluator key.
 */
internal object NexusVisualLessonPermit {
    const val LOCATOR = "nexus.owned-visual-continuation/1"
    private const val ALIAS = "nexus.owner.visual-construction.v1"
    private val p = NexusCorpusProtocol
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** Created on an explicit approval attempt only; never during preview,
     * opening a saved job or merely entering the workspace. */
    @Synchronized private fun key(enroll: Boolean): ByteArray {
        if (enroll && !store().containsAlias(ALIAS)) {
            val params = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(params)
                generateKeyPair()
            }
        }
        return store().getCertificate(ALIAS)?.publicKey?.encoded
            ?: throw Problem("The original phone approval key is unavailable. This lesson cannot be resumed.")
    }

    private class Operation(val recipe: Recipe, val inspected: NexusVisualRights.Open, val signer: Signature)

    private suspend fun confirm(host: Activity, checked: Operation, signal: CancellationSignal): ByteArray {
        val auth = CancellationSignal()
        try {
            return suspendCancellableCoroutine { result ->
                result.invokeOnCancellation { auth.cancel() }
                signal.setOnCancelListener { auth.cancel() }
                signal.throwIfCanceled()
                val prompt = BiometricPrompt.Builder(host)
                    .setTitle("Approve this private lesson")
                    .setSubtitle(if (checked.inspected.selection.profile == NexusVisualIntake.Profile.RADIOMETRIC)
                        "Virtual light study only. No camera measurements."
                        else if (checked.recipe.frame != null) "Whole picture and the reviewed line edit"
                        else "Only the reviewed image detail and your edit")
                    .setDescription("Allow up to " + NexusVisualIntake.STEPS +
                        " updates on this phone. No upload or approval of results.")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .setConfirmationRequired(true).build()
                checked.recipe.requireReview(System.currentTimeMillis())
                prompt.authenticate(BiometricPrompt.CryptoObject(checked.signer), auth, host.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (result.isActive) result.resumeWithException(
                                Problem("Phone approval didn’t finish. No learning was started."))
                        }
                        override fun onAuthenticationSucceeded(response: BiometricPrompt.AuthenticationResult) {
                            if (!result.isActive) return
                            try {
                                signal.throwIfCanceled()
                                checked.recipe.requireReview(System.currentTimeMillis())
                                val signer = checkNotNull(response.cryptoObject?.signature)
                                require(signer === checked.signer)
                                signer.update(p.utf8(checked.inspected.pin.scope))
                                val proof = signer.sign()
                                signal.throwIfCanceled()
                                result.resume(proof)
                            } catch (failure: Exception) {
                                if (result.isActive) result.resumeWithException(failure)
                            }
                        }
                    })
            }
        } finally {
            signal.setOnCancelListener(null)
            auth.cancel()
        }
    }

    /** No pixels or held-out paths in the locator, worker or private recipe. */
    class Approved internal constructor(val recipe: Recipe, val job: String, val binding: String,
                                        val trusted: String, val roster: String, private val proof: String) {
        val uri: Uri get() = Uri.parse(recipe.reference)
        val profile get() = recipe.profile.code
        val proofSha get() = NexusVisualRights.hash(decode())
        fun locator(): JSONObject = JSONObject().put("schema", LOCATOR).put("profile", profile)
            .put("job", job).put("binding", binding).put("maximum", recipe.maximum)
            .put("proof", proofSha).put("roster", roster).put("trusted", trusted)
        fun record(): JSONObject = locator().put("lesson", recipe.wire()).put("signature", proof)
        private fun decode(): ByteArray {
            require(proof.length in 1..172)
            return Base64.decode(proof, Base64.NO_WRAP).also {
                require(it.size in 1..128 && Base64.encodeToString(it, Base64.NO_WRAP) == proof)
            }
        }

        fun requireCurrentWindow(now: Long) {
            if (!recipe.current(now))
                throw Problem("This phone approval is no longer current. Close it and review a new lesson.")
        }

        fun reopen(c: Context, signal: CancellationSignal,
                   showVerified: ((IntArray) -> Unit)? = null): Pair<NexusVisualRights.Open, ByteArray> =
            verify(c, signal, retained = true, showVerified = showVerified)

        fun recheck(c: Context, signal: CancellationSignal, projection: NexusVisualLessonSource.Projection?) =
            verify(c, signal, retained = true, showVerified = null, projection = projection)

        /** The repair picker gives temporary access, not permission to keep
         * a changed or unapproved document. A byte match alone is insufficient.
         * The caller still reopens under the retained grant before display. */
        fun restoreRead(c: Context, selected: Uri, signal: CancellationSignal) {
            signal.throwIfCanceled()
            if (selected != uri || !NexusCreatorWriting.local(c, selected))
                throw Problem("Choose the original at its saved location, not another copy.")
            val input = verify(c, signal, retained = false, showVerified = null).first
            NexusVisualLessonVault.admit(c, input, recipe, signal)
            blocked(c, profile)?.let { throw Problem(it) }
            val latest = NexusVisualLessonVault.load(c, locator())
            require(p.same(latest.record(), record()))
            requireCurrentWindow(System.currentTimeMillis())
            signal.throwIfCanceled()
            NexusRetainedRead.retain(c, selected)
        }

        /** Rebuild from the currently readable selected original, not from
         * a retained thumbnail or caller-supplied teaching documents. */
        private fun verify(c: Context, signal: CancellationSignal, retained: Boolean,
                           showVerified: ((IntArray) -> Unit)?,
                           projection: NexusVisualLessonSource.Projection? = null): Pair<NexusVisualRights.Open, ByteArray> {
            signal.throwIfCanceled()
            requireCurrentWindow(System.currentTimeMillis())
            val owner = key(false)
            require(NexusVisualRights.hash(owner) == trusted && uri.toString() == recipe.reference)
            val pixels = NexusVisualLessonSource.detail(c, uri, recipe.original, recipe.crop, signal,
                retained = retained, frame = recipe.frame, projection = projection)
            val opened = recipe.inspect(pixels, owner)
            val signature = decode()
            require(opened.roster == roster && opened.pin.job == job && opened.pin.binding == binding &&
                opened.pin.maximumStorageBytes == recipe.maximum)
            NexusVisualIntake.requireCurrent(opened.selection, owner, opened.pin, signature, System.currentTimeMillis())
            signal.throwIfCanceled()
            showVerified?.invoke(pixels)
            return opened to signature
        }

        companion object {
            fun read(row: JSONObject): Approved {
                val result = Approved(Recipe.read(row.getJSONObject("lesson")), row.getString("job"), row.getString("binding"),
                    row.getString("trusted"), row.getString("roster"), row.getString("signature"))
                require(p.uuid.matches(result.job) && p.same(result.record(), row))
                return result
            }
        }
    }

    /** This is only a preflight. The existing native learning lease and
     * identity transition remain authoritative if state changes later. */
    fun blocked(c: Context, profile: String): String? {
        val state = NexusIntegratedExecutables.firstUse(c, profile)
        return when {
            state.trial -> "Review the retained trial in Results before starting another lesson."
            state.learning == "running" -> "A lesson is running. Wait until it finishes or pauses."
            state.pending -> "Finish preparing the saved result before starting another lesson."
            else -> null
        }
    }

    /** Called only by the explicit owner confirmation button. The caller
     * must still be foregrounded on return before opening a native job. */
    suspend fun approve(host: Activity, proposed: Recipe, displayed: IntArray, signal: CancellationSignal,
                        beforePrompt: () -> Unit): Approved {
        val c = host.applicationContext
        val recipe = Recipe.read(proposed.wire())
        recipe.requireReview(System.currentTimeMillis())
        val selected = Uri.parse(recipe.reference)
        require(recipe.profile == NexusVisualIntake.Profile.IMAGE || !NexusVisualLessonLibrary.ownsUri(c, selected))
        val reviewed = displayed.copyOf()
        val checked = withContext(Dispatchers.IO) {
            signal.throwIfCanceled()
            blocked(c, recipe.profile.code)?.let { throw Problem(it) }
            if (c.getSystemService(KeyguardManager::class.java)?.isDeviceSecure != true)
                throw Problem("Set up a phone screen lock to approve a personal lesson. Fingerprints aren’t required.")
            require(NexusCreatorTraining.fullAvailable(recipe.profile.code))
            val pixels = NexusVisualLessonSource.detail(c, selected, recipe.original, recipe.crop, signal,
                retained = false, frame = recipe.frame)
            require(pixels.contentEquals(reviewed))
            recipe.requireReview(System.currentTimeMillis())
            val owner = key(true)
            val input = recipe.inspect(pixels, owner)
            NexusCreatorSpans.review(c, recipe.profile.code, input.pin.job, recipe.maximum, signal)
            NexusVisualLessonVault.admit(c, input, recipe, signal, newApproval = true)
            recipe.requireReview(System.currentTimeMillis())
            val signer = Signature.getInstance("SHA256withECDSA").apply {
                initSign(store().getKey(ALIAS, null) as PrivateKey)
            }
            Operation(recipe, input, signer)
        }
        signal.throwIfCanceled()
        recipe.requireReview(System.currentTimeMillis())
        beforePrompt()
        val signature = confirm(host, checked, signal)
        signal.throwIfCanceled()
        return withContext(Dispatchers.IO) {
            val opened = checked.inspected
            blocked(c, recipe.profile.code)?.let { throw Problem(it) }
            NexusVisualIntake.requireCurrent(opened.selection, key(false), opened.pin, signature, System.currentTimeMillis())
            signal.throwIfCanceled()
            Approved(recipe, opened.pin.job, opened.pin.binding, NexusVisualRights.hash(opened.owner), opened.roster,
                Base64.encodeToString(signature, Base64.NO_WRAP))
        }
    }

    /** Only foreground approval may retain an external read. Library
     * access remains an exact local receipt, never converted into a grant. */
    fun retain(c: Context, approval: Approved, signal: CancellationSignal) {
        signal.throwIfCanceled()
        approval.requireCurrentWindow(System.currentTimeMillis())
        if (NexusVisualLessonLibrary.ownsUri(c, approval.uri)) {
            require(approval.profile == "E01")
            require(NexusVisualLessonSource.hasRead(c, approval.uri))
        } else {
            require(NexusCreatorWriting.local(c, approval.uri))
            NexusRetainedRead.retain(c, approval.uri)
        }
        val input = approval.reopen(c, signal).first
        NexusVisualLessonVault.keep(c, approval, input, signal)
    }
}
