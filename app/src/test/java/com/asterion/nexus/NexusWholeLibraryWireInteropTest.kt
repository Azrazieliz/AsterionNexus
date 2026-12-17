package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

/** Independent byte fixture in verification/nexus-whole-library/wire-v1.json.
 * It carries no owner signature and never authorizes learning. */
class NexusWholeLibraryWireInteropTest {
    @Test fun oddFinalPageUsesStandardUtf8AndMatchesPortableBinaryFixture() {
        val w=NexusWholeLibraryWire
        val id="95422edc-2706-4bfc-a4da-616a79b01725"
        val rows=(129L..130L).map { ordinal ->
            val location=ordinal*3
            val hash=ordinal.toString(16).padStart(64,'a')
            NexusWholeLibraryWire.Source(ordinal,NexusLibraryLearningApproval.Pin(
                location,hash,2048L+ordinal,"image/jpeg","registered:2:"+location+":"+hash),
                "Étage 🎨 "+ordinal)
        }
        val root="3a5fb6c2704f087a70f336b26afcb6994e33e7e7689675d5359c0e69552afc40"
        val left="bdfaf36be6ed2c01bacf8ea6da81c2faf63e246513bef2b4400b83c5a89f25ab"
        val captured=1760000000000L
        val manifest=NexusWholeLibraryWire.Manifest(id,"E01","1".repeat(64),456,captured,
            130,130L*2048+130L*131/2,NexusWholeLibraryWire.Omissions(1,2,3,4,5),128L shl 20,root)
        val issued=captured+60_000L
        val authority=NexusWholeLibraryWire.Authority(manifest,"2".repeat(64),issued,issued+w.APPROVAL_WINDOW)
        assertEquals("5693e87be1657f2fbe0a667b8611e9c53940e4be28cd5b07fadcab9dfab2e34f",w.leaf(id,2,rows))
        assertEquals("1f63ee33128c69efb07c622cd60568dfa26878f667a785e5319ca879187be9f1",w.digest(manifest.bytes()))
        assertEquals("8de9c4b74ec99c1fb66f90674d7f7b1a9619a9bc8a1b3eba5a94553c922c72e0",w.digest(authority.bytes()))
        assertEquals(authority,NexusWholeLibraryWire.Authority.read(authority.bytes()))

        var proofCalls=0
        assertTrue(w.verify(manifest,2,rows) { level,position ->
            proofCalls++
            assertEquals(1,level)
            assertEquals(0L,position)
            left
        })
        assertEquals(1,proofCalls)
    }
}
