package com.asterion.nexus

import com.asterion.nexus.NexusLibraryLearningApproval.Approval
import com.asterion.nexus.NexusLibraryLearningApproval.Manifest
import com.asterion.nexus.NexusLibraryLearningApproval.Pin
import com.asterion.nexus.NexusLibraryLearningApproval.Profile
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class NexusLibraryLearningApprovalTest {
    private val now = 1761234567890L
    private val end = now + 30L * 24 * 60 * 60 * 1000
    private val owner = key()
    private fun key() = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }
    private fun digest(raw: ByteArray) = MessageDigest.getInstance("SHA-256").digest(raw)
        .joinToString("") { "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }

    private fun photo(id: Long, mime: String = "image/png", bytes: Long = 1200) =
        Pin(id, id.toString(16).padStart(64,'a'), bytes, mime, "registered:2:$id:" + "b".repeat(64))

    private fun manifest(pins: List<Pin> = listOf(photo(9), photo(7)), profile: Profile = Profile.DRAWING,
                         windowEnd: Long = end, budget: Long = 128L shl 20,
                         recipeVersion: String = NexusLibraryLearningApproval.RECIPE_VERSION) =
        Manifest("fac98763-908e-435b-a6fe-f312c66b4bff", profile, "c".repeat(32) + ":7",
            "d".repeat(64), digest(owner.public.encoded), budget, now, windowEnd, pins, recipeVersion)

    private fun signature(m: Manifest) = Signature.getInstance("SHA256withECDSA").run {
        initSign(owner.private); update(m.wire()); sign()
    }

    @Test fun codecPinsExactLocationOrderBoundAndTime() {
        val scope = manifest()
        val decoded = Manifest.read(scope.wire())
        assertArrayEquals(scope.wire(), decoded.wire())
        assertEquals(scope.sources, decoded.sources)
        assertEquals(128L shl 20, decoded.approvedStorageBytes)
        assertTrue(decoded.current(now))
        assertTrue(decoded.current(end - 1))
        assertFalse(decoded.current(now - 1))
        assertFalse(decoded.current(end))
        assertThrows(IllegalArgumentException::class.java) { Manifest.read(scope.wire() + byteArrayOf(0)) }
        assertThrows(IllegalArgumentException::class.java) { manifest(windowEnd = end + 1) }
    }

    @Test fun noDigestDuplicateWrongModalityOrReordering() {
        assertThrows(IllegalArgumentException::class.java) { manifest(listOf(photo(7),photo(9))) }
        assertThrows(IllegalArgumentException::class.java) {
            manifest(listOf(photo(9),photo(7).copy(sha256 = photo(9).sha256)))
        }
        assertThrows(IllegalArgumentException::class.java) { manifest(listOf(photo(9,"text/plain"))) }
        assertThrows(IllegalArgumentException::class.java) {
            manifest(listOf(photo(9,bytes = Profile.DRAWING.maximumSourceBytes + 1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Pin(9, "a".repeat(64), 100, "image/png", "registered:2:11:" + "b".repeat(64))
        }
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java) { Profile.parse("E09") }
    }

    @Test fun oldSignatureCannotApproveAnotherRevisionBudgetOrTime() {
        val scope = manifest()
        val proof = signature(scope)
        val address = digest(scope.wire())
        assertTrue(scope.verify(owner.public, proof))
        assertFalse(scope.verify(key().public, proof))
        assertFalse(manifest(budget = scope.approvedStorageBytes + 1).verify(owner.public, proof))
        assertFalse(manifest(recipeVersion = "nexus-library-native-component/2").verify(owner.public, proof))
        assertFalse(manifest(listOf(photo(9), photo(7, bytes = 1201))).verify(owner.public, proof))
        assertThrows(IllegalArgumentException::class.java) {
            Approval.authenticated(scope, "a".repeat(64), owner.public, proof, now)
        }
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java) {
            Approval.authenticated(scope, address, owner.public, proof, end)
        }
    }

    @Test fun anotherRecipeCannotRunEvenAfterAValidSignature() {
        val scope = manifest(recipeVersion = "nexus-library-native-component/2")
        val proof = signature(scope)
        assertTrue(scope.verify(owner.public, proof))
        assertThrows(NexusLibraryLearningApproval.Unavailable::class.java) {
            Approval.authenticated(scope, digest(scope.wire()), owner.public, proof, now)
        }
    }

    @Test fun batchesCannotAddASourceOrReuseAnOutOfRangeOrdinal() {
        val scope = manifest((10L downTo 6L).map { photo(it) })
        val approval = Approval.authenticated(scope, digest(scope.wire()), owner.public, signature(scope), now)
        assertEquals(2, approval.batchCount)
        assertEquals(4, approval.batchSize)
        assertEquals(approval.approvedStorageBytes, (0 until approval.batchCount).sumOf(approval::batchStorageBytes))
        assertThrows(IllegalArgumentException::class.java) { approval.batchStorageBytes(2) }
        assertEquals(scope.sources.take(4), approval.batch(0))
        assertEquals(scope.sources.drop(4), approval.batch(1))
        assertThrows(IllegalArgumentException::class.java) { approval.batch(2) }
        assertThrows(UnsupportedOperationException::class.java) { (approval.sources as MutableList<Pin>).clear() }
    }
}
