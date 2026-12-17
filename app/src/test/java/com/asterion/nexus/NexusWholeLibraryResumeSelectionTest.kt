package com.asterion.nexus

import com.asterion.nexus.NexusWholeLibraryResumeSelection.Hint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.PublicKey

class NexusWholeLibraryResumeSelectionTest {
    private val older = "1".repeat(64)
    private val newer = "2".repeat(64)

    @Test fun forceStopWithoutTaskBundleReopensTheExactOlderApprovalOnly() {
        val choice = NexusWholeLibraryResumeSelection.choose(listOf(newer,older),null,Hint.Saved(older))
        assertEquals(older,choice.address)
        assertFalse(choice.lastUnavailable)
        // Android may restore a stale task bundle after another screen saved
        // its exact selection. The verified durable address takes precedence.
        val restored = NexusWholeLibraryResumeSelection.choose(listOf(newer,older),newer,Hint.Saved(older))
        assertEquals(older,restored.address)
    }

    @Test fun unavailableOrExpiredAddressNeverSubstitutesAnotherApproval() {
        val expiredOrWithdrawn = NexusWholeLibraryResumeSelection.choose(listOf(newer),older,Hint.Saved(older))
        assertNull(expiredOrWithdrawn.address)
        assertTrue(expiredOrWithdrawn.lastUnavailable)
        val lostSigningKey = NexusWholeLibraryResumeSelection.choose(listOf(newer),null,Hint.Unverified)
        assertNull(lostSigningKey.address)
        assertTrue(lostSigningKey.lastUnavailable)
        assertNull(NexusWholeLibraryResumeSelection.choose(listOf(newer,older),null,Hint.Absent).address)
        assertEquals(newer,NexusWholeLibraryResumeSelection.choose(listOf(newer),null,Hint.Absent).address)
    }

    @Test fun javaRecipeConstantCannotSubstituteForTheNewNativeLinkCheck() {
        assertFalse(NexusWholeLibraryLearningDriver.linkedForFixture(OldJavaOwner::class.java))
        assertFalse(NexusWholeLibraryLearningDriver.linkedForFixture(UnlinkedJavaOwner::class.java))
        assertTrue(NexusWholeLibraryLearningDriver.linkedForFixture(LinkedShapeFixture::class.java))
    }

    open class OldJavaOwner {
        companion object {
            @JvmStatic fun wholeLibraryVisualComponentSchema() = "nexus-whole-library-visual-component/1"
            @JvmStatic fun advanceLibraryVisualComponentStored(
                a: ByteArray,b: ByteArray,c: ByteArray,d: ByteArray,e: ByteArray,f: ByteArray,g: ByteArray,
                h: ByteArray,i: ByteArray,j: ByteArray,k: ByteArray,l: PublicKey,m: PublicKey,n: File,o: Long
            ): ByteArray = error("Shape probe must not dispatch the optimizer")
            @JvmStatic fun verifyLibraryVisualComponentStored(
                a: ByteArray,b: ByteArray,c: ByteArray,d: ByteArray,e: ByteArray,f: ByteArray,g: ByteArray,
                h: PublicKey,i: PublicKey,j: File,k: Long
            ) { error("Shape probe must not read optimizer weights") }
        }
    }

    class UnlinkedJavaOwner : OldJavaOwner() {
        companion object {
            @JvmStatic fun linkedWholeLibraryVisualComponentSchema(): String = throw UnsatisfiedLinkError()
        }
    }

    class LinkedShapeFixture : OldJavaOwner() {
        companion object {
            // Neutral shape fixture, not evidence that the actual Files JNI links.
            @JvmStatic fun linkedWholeLibraryVisualComponentSchema() = "nexus-whole-library-visual-component/1"
        }
    }
}
