package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec

/**
 * Verified ingress for the new E07 passage-clearance receipt. Current native
 * phone-review code cannot issue this receipt; an old reservation, operator
 * proof or competence outcome cannot be repurposed as one. No key is created,
 * chosen from imported data or exposed as a signer here.
 */
internal object NexusWritingLibraryEvaluatorIngress {
    const val OWNER_SIGNING_ALIAS="nexus.owner.writing-library-component.v1"
    private const val SPKI="302a300506032b6570032100"
    private val wire=NexusWholeLibraryWire
    private val p=NexusCorpusProtocol

    /** This points to the exact prospectively sealed native E07 reservation,
     * not to a typed draft, another review of the same model, or past results. */
    data class Reservation(
        val candidate:String,val allocation:String,val generation:String,
        val sealedSha256:String,val sealedBytes:Long,val evaluatorNamespace:String,val evaluatorSha256:String
    ) {
        init {
            require(p.uuid.matches(evaluatorNamespace)&&sealedBytes>0L)
            listOf(candidate,allocation,generation,sealedSha256,evaluatorSha256).forEach {
                require(p.sha.matches(it)&&it.any { digit -> digit!='0' })
            }
        }

        val digest:String get() {
            val sink=ByteArrayOutputStream()
            DataOutputStream(sink).use { out ->
                fun text(value:String) {
                    val bytes=value.toByteArray(Charsets.UTF_8)
                    out.writeInt(bytes.size);out.write(bytes)
                }
                text("nexus.e07.protected-reservation/1");text("E07")
                text(candidate);text(allocation);text(generation);text(sealedSha256);out.writeLong(sealedBytes)
                text(evaluatorNamespace);text(evaluatorSha256)
            }
            return wire.digest(sink.toByteArray())
        }
    }

    private data class Installed(val reservation:Reservation,val evaluator:PublicKey)

    private fun evaluatorKey(raw:String):PublicKey {
        require(p.sha.matches(raw)&&raw.any{it!='0'})
        val hex=SPKI+raw
        val spki=ByteArray(hex.length/2){i->hex.substring(i*2,i*2+2).toInt(16).toByte()}
        return KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(spki)).also {
            require(it.encoded.contentEquals(spki))
        }
    }

    private fun installed(c:Context,candidate:String,signal:CancellationSignal):Installed {
        val existing=NexusPhoneReview.writingReservationAuthority(c,candidate,signal)
        val key=evaluatorKey(existing.key)
        val sealed=existing.seal
        require(sealed.candidate==candidate)
        val reservation=Reservation(candidate,existing.allocation,sealed.generation,sealed.sha256,sealed.bytes,
            existing.namespace,wire.digest(key.encoded))
        return Installed(reservation,key)
    }

    /** The future dedicated E07 owner prompt must have enrolled this exact
     * per-use device key. Missing/invalid state closes admission, rather
     * than importing another key or asking a producer signer for consent. */
    private fun ownerKey():PublicKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val certificate=store.getCertificate(OWNER_SIGNING_ALIAS)
            ?:throw NexusLibraryLearningApproval.Unavailable("Writing Library approval isn't enrolled on this phone.")
        val privateKey=store.getKey(OWNER_SIGNING_ALIAS,null) as? PrivateKey
            ?:throw NexusLibraryLearningApproval.Unavailable("The original Writing Library approval key is unavailable.")
        val spec=KeyFactory.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore")
            .getKeySpec(privateKey,KeyInfo::class.java)
        require(spec.isUserAuthenticationRequired&&spec.userAuthenticationValidityDurationSeconds<=0&&
            (spec.purposes and KeyProperties.PURPOSE_SIGN)!=0)
        return certificate.publicKey
    }

    /** Metadata only, never raw held-out passages. This does not enroll a
     * review or re-open an original. Re-check the installed reservation at
     * admission even when a caller retained this descriptor. */
    fun reservation(c:Context,candidate:String,signal:CancellationSignal):Reservation =
        installed(c,candidate,signal).reservation

    /** Proof input must be the new exact Ed25519 receipt from the enrolled
     * evaluator. Supplying a receipt may not choose keys, change partitions,
     * unseal reserved evidence, derive labels, or start native execution. */
    fun admit(c:Context,candidate:String,scope:NexusWritingLibraryAuthority.Scope,ownerProof:ByteArray,
              pageIndex:Long,rows:List<NexusWholeLibraryWire.Source>,siblings:List<NexusWholeLibraryWire.Sibling>,
              ordinal:Long,receipt:NexusWritingLibraryAuthority.Clearance,receiptProof:ByteArray,
              signal:CancellationSignal):NexusWritingLibraryAuthority.PreparedAuthority {
        signal.throwIfCanceled()
        val enrolled=installed(c,candidate,signal)
        val owner=ownerKey()
        val granted=verify(scope,ownerProof,owner,enrolled.reservation,enrolled.evaluator,pageIndex,rows,siblings,
            ordinal,receipt,receiptProof,System.currentTimeMillis())
        val latest=installed(c,candidate,signal)
        val now=System.currentTimeMillis()
        require(latest.reservation==enrolled.reservation&&latest.evaluator.encoded.contentEquals(enrolled.evaluator.encoded)&&
            ownerKey().encoded.contentEquals(owner.encoded)&&scope.current(now)&&now<receipt.expiresAt) {
            "The independently reserved Writing evidence changed."
        }
        signal.throwIfCanceled()
        return granted
    }

    // Pure verification seam for neutral proof vectors. Production always
    // calls admit(), which reopens locally enrolled, current exact authority.
    internal fun verify(scope:NexusWritingLibraryAuthority.Scope,ownerProof:ByteArray,trustedOwner:PublicKey,
                        reservation:Reservation,enrolledEvaluator:PublicKey,pageIndex:Long,
                        rows:List<NexusWholeLibraryWire.Source>,siblings:List<NexusWholeLibraryWire.Sibling>,
                        ordinal:Long,receipt:NexusWritingLibraryAuthority.Clearance,receiptProof:ByteArray,
                        now:Long):NexusWritingLibraryAuthority.PreparedAuthority {
        require(reservation.evaluatorSha256==wire.digest(enrolledEvaluator.encoded)&&
            scope.evaluatorSha256==reservation.evaluatorSha256&&scope.partitionSha256==reservation.digest&&
            receipt.partitionSha256==reservation.digest)
        val approved=NexusWritingLibraryAuthority.Approved.authenticate(scope,ownerProof,trustedOwner,enrolledEvaluator,now)
        val member=approved.member(pageIndex,rows,siblings,ordinal,now)
        return approved.clear(member,receipt,receiptProof,now)
    }
}
