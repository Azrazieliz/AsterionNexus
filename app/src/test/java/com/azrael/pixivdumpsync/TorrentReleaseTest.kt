package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class TorrentReleaseTest {
    private val proof=TorrentRelease("7239ace0-f7a0-413e-9409-7555b7970729",
        "a".repeat(64),"b".repeat(64),"Books","2,5",listOf("c".repeat(64),"d".repeat(64)))

    @Test fun confirmationCoversTheDescriptorSelectionAndEveryOriginal(){
        assertEquals(proof,TorrentRelease.decode(proof.encode()))
        val token=proof.confirmation()
        listOf(proof.copy(folder="Videos"),proof.copy(indices="2,6"),
            proof.copy(descriptor="a".repeat(63)+"1"),proof.copy(report="0".repeat(64)),
            proof.copy(hashes=proof.hashes.reversed()),
            proof.copy(revision="7239ace0-f7a0-413e-9409-7555b7970730")).forEach{
            assertNotEquals(token,it.confirmation())
        }
    }

    @Test fun incompleteOrAmbiguousSelectionsNeverRoundTrip(){
        val raw=proof.encode()
        listOf(raw+"\n",raw.dropLast(1),raw.replace("2,5","2,2"),
            raw.replace("2,5","2,5,8"),raw.replace("2,5","5,2"),
            raw.replace("2,5","2,20000")).forEach{
            assertTrue(runCatching{TorrentRelease.decode(it)}.isFailure)
        }
    }
}
