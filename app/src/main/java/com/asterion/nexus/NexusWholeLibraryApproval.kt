package com.asterion.nexus

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One explicit owner authorization over the complete captured eligible
 * local Library, not a series of smaller approval prompts or fresh inputs.
 * No cloud reads, evaluator authority or automatic activation. */
internal object NexusWholeLibraryApproval {
    private const val ALIAS = "nexus.owner.whole-library-component.v1"
    private const val REVIEW_WINDOW = 20L * 60L * 1000L
    private val w = NexusWholeLibraryWire
    private val roster = NexusWholeLibraryRoster

    class LibraryReview internal constructor(internal val manifest:NexusWholeLibraryWire.Manifest) {
        val profile get()=manifest.profile
        val manifestSha256 get()=manifest.root
        val eligibleCount get()=manifest.eligibleCount
        val eligibleSourceBytes get()=manifest.eligibleSourceBytes
        val omissions get()=manifest.omissions
        val approvedStorageBytes get()=manifest.approvedStorageBytes
        val capturedAtUtcMs get()=manifest.capturedAtUtcMs
    }

    class LibraryApproval internal constructor(internal val authority:NexusWholeLibraryWire.Authority,
                                               val approvalSha256:String) {
        val profile get()=authority.manifest.profile
        val recipeVersion get()=w.RECIPE
        val manifestSha256 get()=authority.manifest.root
        val eligibleCount get()=authority.manifest.eligibleCount
        val approvedStorageBytes get()=authority.manifest.approvedStorageBytes
        val approvedAtUtcMs get()=authority.approvedAt
        val expiresAtUtcMs get()=authority.expiresAt
    }

    class LibraryPage internal constructor(sources:List<NexusWholeLibraryWire.Source>,
                                           val nextOrdinal:Long,val end:Boolean) {
        val sources: List<NexusWholeLibraryWire.Source> = java.util.Collections.unmodifiableList(sources.toList())
    }

    /** Read-only handoff to a future native verifier. The owner's signable
     * authority and the full leaf are small, canonical binary frames. */
    class LibraryWitness internal constructor(
        val pageIndex:Long, manifestBytes:ByteArray, authorityBytes:ByteArray,
        ownerSpki:ByteArray, ownerProof:ByteArray, leafBytes:ByteArray,
        sources:List<NexusWholeLibraryWire.Source>, siblings:List<NexusWholeLibraryWire.Sibling>
    ) {
        private val manifest=manifestBytes.copyOf()
        private val authority=authorityBytes.copyOf()
        private val spki=ownerSpki.copyOf()
        private val signature=ownerProof.copyOf()
        private val leaf=leafBytes.copyOf()
        val manifestBytes get()=manifest.copyOf()
        val authorityBytes get()=authority.copyOf()
        val ownerSpki get()=spki.copyOf()
        val ownerProof get()=signature.copyOf()
        val leafBytes get()=leaf.copyOf()
        val sources:List<NexusWholeLibraryWire.Source> = java.util.Collections.unmodifiableList(sources.toList())
        val siblings:List<NexusWholeLibraryWire.Sibling> = java.util.Collections.unmodifiableList(siblings.toList())
    }

    data class Prepared<T:Any>(val source:NexusWholeLibraryWire.Source,val sample:T)
    class UnsupportedOriginal : IllegalArgumentException("The enrolled original cannot supply this visual component.")

    /** Fail closed while only the existing 16-observation native acquisition
     * is installed. A Kotlin manifest is not a native optimizer continuation. */
    fun available(profile:String):Boolean {
        if(!NexusLibraryLearningApproval.supports(profile))return false
        return try {
            val api=Class.forName("org.asterion.runtime.InitialAcquisition",false,javaClass.classLoader)
            val schema=api.getMethod("wholeLibraryVisualComponentSchema")
            java.lang.reflect.Modifier.isStatic(schema.modifiers) && schema.returnType==String::class.java &&
                schema.invoke(null)==w.RECIPE
        } catch (_:ReflectiveOperationException) { false }
          catch (_:LinkageError) { false }
          catch (_:SecurityException) { false }
    }

    fun resumableReviewBudget(c:Context,profile:String,signal:CancellationSignal):Long? =
        roster.resumableBudget(c,profile,signal)

    fun reviewLibrary(c:Context,profile:String,approvedStorageBytes:Long,signal:CancellationSignal,
                      progress:(Long)->Unit):LibraryReview =
        LibraryReview(roster.capture(c,profile,approvedStorageBytes,signal,progress))

    private fun page(c:Context,manifest:NexusWholeLibraryWire.Manifest,afterOrdinal:Long,limit:Int,
                     signal:CancellationSignal):LibraryPage {
        val rows=roster.range(c,manifest,afterOrdinal,limit,signal)
        val next=rows.lastOrNull()?.ordinal?:afterOrdinal
        return LibraryPage(rows,next,next==manifest.eligibleCount)
    }

    fun reviewLibraryPage(c:Context,review:LibraryReview,afterOrdinal:Long,limit:Int,
                          signal:CancellationSignal):LibraryPage =
        page(c,review.manifest,afterOrdinal,limit,signal)

    private fun keystore()=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized private fun key(enroll:Boolean):PublicKey {
        if(enroll&&!keystore().containsAlias(ALIAS)) {
            val config=KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(true).setUserAuthenticationParameters(0,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore").apply {
                initialize(config);generateKeyPair()
            }
        }
        return keystore().getCertificate(ALIAS)?.publicKey
            ?:throw NexusLibraryLearningApproval.Unavailable("This phone’s original whole-Library approval key is unavailable.")
    }

    private fun checkReview(c:Context,review:LibraryReview,signal:CancellationSignal) {
        signal.throwIfCanceled()
        require(roster.manifest(c,review.manifest.id,signal)==review.manifest) { "The Library review changed." }
        if(System.currentTimeMillis()-review.capturedAtUtcMs !in 0..REVIEW_WINDOW)
            throw NexusLibraryLearningApproval.Unavailable("This Library review expired. Refresh the selection before approving.")
    }

    private class Confirmation(val scope:NexusWholeLibraryWire.Authority,val signer:Signature,val key:PublicKey)

    private suspend fun confirm(host:Activity,checked:Confirmation,signal:CancellationSignal):ByteArray {
        val confirm=CancellationSignal()
        try {
            return suspendCancellableCoroutine { result ->
                result.invokeOnCancellation { confirm.cancel() }
                signal.setOnCancelListener { confirm.cancel() }
                signal.throwIfCanceled()
                val native=BiometricPrompt.Builder(host)
                    .setTitle("Approve learning from Library")
                    .setSubtitle("${checked.scope.manifest.eligibleCount} eligible originals · private to this phone")
                    .setDescription("Confirm you may use these originals. Only this saved Library scope is approved. No upload or activation.")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .setConfirmationRequired(true).build()
                native.authenticate(BiometricPrompt.CryptoObject(checked.signer),confirm,host.mainExecutor,
                    object:BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationError(errorCode:Int,errString:CharSequence) {
                            if(result.isActive)result.resumeWithException(
                                NexusLibraryLearningApproval.Unavailable("Phone approval didn’t finish. No learning was started."))
                        }
                        override fun onAuthenticationSucceeded(response:BiometricPrompt.AuthenticationResult) {
                            if(!result.isActive)return
                            try {
                                signal.throwIfCanceled()
                                require(checked.scope.current(System.currentTimeMillis()))
                                val signer=checkNotNull(response.cryptoObject?.signature)
                                require(signer===checked.signer)
                                signer.update(checked.scope.bytes())
                                val proof=signer.sign()
                                signal.throwIfCanceled()
                                result.resume(proof)
                            } catch(failure:Exception) {
                                if(result.isActive)result.resumeWithException(failure)
                            }
                        }
                    })
            }
        } finally {
            signal.setOnCancelListener(null)
            confirm.cancel()
        }
    }

    /** Invoked by the one reviewed scope confirmation. A successful grant
     * never starts a worker; the native runner consumes it explicitly. */
    suspend fun approveLibrary(host:Activity,review:LibraryReview,signal:CancellationSignal,
                               beforePrompt:()->Unit):LibraryApproval {
        val c=host.applicationContext
        val checked=withContext(Dispatchers.IO) {
            checkReview(c,review,signal)
            if(!available(review.profile))
                throw NexusLibraryLearningApproval.Unavailable("This installation cannot train over a complete Library roster.")
            if(c.getSystemService(KeyguardManager::class.java)?.isDeviceSecure!=true)
                throw NexusLibraryLearningApproval.Unavailable("Set up a phone screen lock to approve Library learning.")
            val key=key(true)
            val now=System.currentTimeMillis()
            val scope=NexusWholeLibraryWire.Authority(review.manifest,w.digest(key.encoded),now,
                Math.addExact(now,w.APPROVAL_WINDOW))
            val signer=Signature.getInstance("SHA256withECDSA").apply {
                initSign(keystore().getKey(ALIAS,null) as PrivateKey)
            }
            Confirmation(scope,signer,key)
        }
        signal.throwIfCanceled()
        beforePrompt()
        val signature=withContext(Dispatchers.Main.immediate) { confirm(host,checked,signal) }
        return withContext(Dispatchers.IO) {
            checkReview(c,review,signal)
            val key=key(false)
            require(key.encoded.contentEquals(checked.key.encoded))
            val address=w.digest(checked.scope.bytes())
            val opened=authenticate(address,NexusWholeLibraryRoster.Proof(checked.scope,signature),key)
            check(roster.save(c,checked.scope,signature,signal)==address)
            opened
        }
    }

    private fun authenticate(address:String,stored:NexusWholeLibraryRoster.Proof,key:PublicKey):LibraryApproval {
        val signed=stored.scope
        val raw=signed.bytes()
        if(!signed.current(System.currentTimeMillis()))
            throw NexusLibraryLearningApproval.Unavailable("This Library permission expired. Existing verified work was kept.")
        require(w.digest(key.encoded)==signed.keyPin && w.digest(raw)==address &&
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key);update(raw);verify(stored.ownerProof)
            }) { "The saved whole-Library phone approval changed." }
        return LibraryApproval(signed,address)
    }

    fun requireLibraryActive(c:Context,approvalSha256:String,signal:CancellationSignal):LibraryApproval {
        signal.throwIfCanceled()
        val stored=roster.proof(c,approvalSha256,signal)
        val value=authenticate(approvalSha256,stored,key(false))
        signal.throwIfCanceled()
        return value
    }

    fun requireLibraryPage(c:Context,approvalSha256:String,afterOrdinal:Long,limit:Int,
                           signal:CancellationSignal):LibraryPage {
        val first=requireLibraryActive(c,approvalSha256,signal)
        val page=page(c,first.authority.manifest,afterOrdinal,limit,signal)
        require(requireLibraryActive(c,approvalSha256,signal).authority==first.authority)
        return page
    }

    fun requireLibraryWitness(c:Context,address:String,pageIndex:Long,
                              signal:CancellationSignal):LibraryWitness {
        val stored=roster.proof(c,address,signal)
        val owner=key(false)
        val approved=authenticate(address,stored,owner)
        val manifest=approved.authority.manifest
        val (sources,siblings)=roster.witness(c,manifest,pageIndex,signal)
        require(requireLibraryActive(c,address,signal).authority==approved.authority)
        return LibraryWitness(pageIndex,manifest.bytes(),approved.authority.bytes(),owner.encoded,
            stored.ownerProof,w.leafBytes(manifest.id,pageIndex,sources),sources,siblings)
    }

    fun activeLibrary(c:Context,profile:String,signal:CancellationSignal):List<LibraryApproval> {
        require(NexusLibraryLearningApproval.supports(profile))
        val active=roster.active(c,profile,System.currentTimeMillis(),signal)
        if(active.isEmpty())return emptyList()
        val owner=key(false)
        return active.map { (address,stored) -> authenticate(address,stored,owner) }
    }

    fun revokeLibrary(c:Context,address:String,signal:CancellationSignal) =
        NexusLessonCustody.enroll(c,signal) { roster.withdraw(c,address,signal) }

    /** Count only exact restorations that subsequently reached verified preparation. */
    fun restoredSources(c:Context,address:String,signal:CancellationSignal):Long =
        roster.restored(c,requireLibraryActive(c,address,signal).authority.manifest,signal)

    fun exclusions(c:Context,address:String,signal:CancellationSignal):Map<NexusWholeLibraryRoster.Exclusion,Long> =
        roster.excluded(c,requireLibraryActive(c,address,signal).authority.manifest,signal)

    /**
     * Bounded, exact per-page processing under existing evidence custody.
     * Hold-out checks run before the original decoder is reachable. Accepted
     * samples are returned only after negative exposure has been indexed.
     * A null result is an explicit recorded format/decoder exclusion; all
     * other errors/cancellation leave this page unconsumed.
     */
    fun <T:Any> prepareLibraryPage(c:Context,approvalSha256:String,reviewed:List<NexusWholeLibraryWire.Source>,
                                   signal:CancellationSignal,prepare:(NexusWholeLibraryWire.Source,NexusRegistry.Item)->T?):
        List<Prepared<T>> = NexusLessonCustody.enroll(c,signal) {
        val selected=reviewed.toList()
        require(selected.size in 1..w.PAGE_SIZE && selected.zipWithNext().all { (left,right) -> left.ordinal < right.ordinal })
        val scope=requireLibraryActive(c,approvalSha256,signal)
        require(available(scope.profile)) { "Unverified whole-Library training runtime." }
        val manifest=scope.authority.manifest
        // Authenticate before invoking arbitrary file preparation, not after.
        for((index,chosen) in selected.groupBy { w.pageOf(it.ordinal) }) {
            val exact=roster.range(c,manifest,w.firstOf(index)-1,w.PAGE_SIZE,signal)
            require(chosen.all { row -> exact.firstOrNull { it.ordinal==row.ordinal }==row })
        }
        val dispositions=ArrayList<Pair<NexusWholeLibraryWire.Source,NexusWholeLibraryRoster.Exclusion?>>(selected.size)
        val prepared=ArrayList<Prepared<T>>(selected.size)
        for(row in selected) {
            signal.throwIfCanceled()
            val digest=setOf(row.pin.sha256)
            try {
                NexusVisualLessonVault.enforceBoundaries(c,digest,emptySet(),signal)
                NexusCreatorPersonalVault.enforceBoundaries(c,digest,emptySet(),signal)
            } catch (_:NexusVisualLesson.Problem) {
                dispositions.add(row to NexusWholeLibraryRoster.Exclusion.PROTECTED_COMPARISON)
                continue
            } catch (_:NexusCreatorLessonSet.Problem) {
                dispositions.add(row to NexusWholeLibraryRoster.Exclusion.PROTECTED_COMPARISON)
                continue
            }
            val exact=try { NexusLibraryLearningApproval.resolveExact(c,listOf(row.pin),signal).single() }
                catch (_:NexusLibraryLearningApproval.Unavailable) {
                    dispositions.add(row to NexusWholeLibraryRoster.Exclusion.LOCAL_ORIGINAL_CHANGED_OR_UNAVAILABLE)
                    continue
                }
            val sample=try { prepare(row,exact) } catch (_:UnsupportedOriginal) { null }
            signal.throwIfCanceled()
            if(sample==null)dispositions.add(row to NexusWholeLibraryRoster.Exclusion.UNSUPPORTED_IMAGE)
            else {
                dispositions.add(row to null)
                prepared.add(Prepared(row,sample))
            }
        }
        require(requireLibraryActive(c,approvalSha256,signal).authority==scope.authority)
        roster.recordDecisions(c,approvalSha256,manifest,dispositions,signal)
        prepared.toList()
    }
}
