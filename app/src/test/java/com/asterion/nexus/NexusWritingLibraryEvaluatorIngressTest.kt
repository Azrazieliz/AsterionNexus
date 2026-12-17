package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class NexusWritingLibraryEvaluatorIngressTest {
    private val wire=NexusWholeLibraryWire
    private val ingress=NexusWritingLibraryEvaluatorIngress
    private fun owner()=KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"));generateKeyPair()
    }
    private fun evaluator()=KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private fun sign(name:String,key:KeyPair,body:ByteArray)=Signature.getInstance(name).run {
        initSign(key.private);update(body);sign()
    }

    private class Fixture {
        val candidate="a".repeat(64)
        val allocation="b".repeat(64)
        val generation="c".repeat(64)
        val sealed="d".repeat(64)
        val namespace="5a1d7449-0d58-478b-929c-b950fd101b60"
        val id="95422edc-2706-4bfc-a4da-616a79b01725"
        val issued=1760000000000L
        val title="Neutral Writing original"
        val sha="e".repeat(64)
        val source=NexusWholeLibraryWire.Source(1,
            NexusLibraryLearningApproval.Pin(2,sha,128,"text/plain","registered:2:2:"+sha),title)
        val root=NexusWholeLibraryWire.leaf(id,0,listOf(source))
    }

    @Test fun onlyTheExactOwnerScopeAndEnrolledEvaluatorAreAcceptedForReservedPassages() {
        val f=Fixture()
        val producer=owner()
        val reviewer=evaluator()
        val reservation=NexusWritingLibraryEvaluatorIngress.Reservation(f.candidate,f.allocation,f.generation,
            f.sealed,215,f.namespace,wire.digest(reviewer.public.encoded))
        val scope=NexusWritingLibraryAuthority.Scope(f.id,"1".repeat(64),2,1,f.root,reservation.digest,
            wire.digest(producer.public.encoded),wire.digest(reviewer.public.encoded),128L shl 20,f.issued,f.issued+300_000L)
        val evidence=NexusWritingLibraryAuthority.Clearance(wire.digest(scope.body()),reservation.digest,1,2,f.sha,
            f.issued+120_000L,listOf("2".repeat(64)))
        val ownerProof=sign("SHA256withECDSA",producer,scope.body())
        val evaluatorProof=sign("Ed25519",reviewer,evidence.body())

        fun verify(active:NexusWritingLibraryEvaluatorIngress.Reservation=reservation,who:KeyPair=reviewer,
                   proof:ByteArray=evaluatorProof,now:Long=f.issued)=
            ingress.verify(scope,ownerProof,producer.public,active,who.public,0,listOf(f.source),emptyList(),1,
                evidence,proof,now)

        val allowed=verify()
        assertEquals(f.sha,allowed.source.pin.sha256)
        assertEquals(evidence.windowSha256,allowed.windowSha256)
        assertThrows(IllegalArgumentException::class.java) { verify(active=reservation.copy(sealedBytes=216)) }
        assertThrows(IllegalArgumentException::class.java) { verify(active=reservation.copy(generation="3".repeat(64))) }
        assertThrows(IllegalArgumentException::class.java) { verify(active=reservation.copy(allocation="4".repeat(64))) }
        assertThrows(IllegalArgumentException::class.java) { verify(who=evaluator()) }
        assertThrows(IllegalArgumentException::class.java) {
            // A signer can authenticate other statement domains. Those
            // signatures must not become Writing passage permissions.
            verify(proof=sign("Ed25519",reviewer,"asterion.independent-outcome/1".toByteArray()))
        }
        assertThrows(IllegalArgumentException::class.java) { verify(now=evidence.expiresAt) }
    }
}
