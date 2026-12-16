package com.asterion.nexus

import com.ailm.android.runtime.StandaloneRuntime
import org.junit.Assert.*
import org.junit.Test

class NexusVisualSelectionTest {
    @Test fun restoredCardRequiresExactSourceEvenForCopiesOfTheSameBytes(){
        val item=StandaloneRuntime.NexusRatingSource(
            "content://cloud/path",54L,103000L,"e".repeat(64),"scope","/folder/a.jpg",
            9_007_199_254_740_999L,"d".repeat(32))
        val stamp=NexusVisualSelection.witness(7,item)
        assertTrue(stamp.matches(Regex("[a-f0-9]{64}")))
        assertEquals(stamp,NexusVisualSelection.witness(7,item.copy()))
        assertNotEquals(stamp,NexusVisualSelection.witness(8,item))
        listOf(item.copy(uri="content://cloud/other"),item.copy(bytes=55),item.copy(modified=null),
            item.copy(sha256=null),item.copy(account="other"),item.copy(path="/folder/b.jpg"),
            item.copy(remoteId=9_007_199_254_741_000L),item.copy(checksum="f".repeat(32)))
            .forEach{assertNotEquals(stamp,NexusVisualSelection.witness(7,it))}
        assertNotEquals(NexusVisualSelection.witness(7,item.copy(account="a/",path="/b")),
            NexusVisualSelection.witness(7,item.copy(account="a",path="//b")))
        assertNotEquals(NexusVisualSelection.witness(7,item.copy(account=null)),
            NexusVisualSelection.witness(7,item.copy(account="")))
    }
}
