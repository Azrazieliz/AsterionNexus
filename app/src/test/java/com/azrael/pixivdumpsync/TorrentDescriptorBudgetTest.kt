package com.azrael.pixivdumpsync
import org.junit.Assert.*
import org.junit.Test
class TorrentDescriptorBudgetTest {
    @Test fun descriptorOverFormerLimitParsesWithAvailableHeap(){
        val comment=ByteArray(9*1024*1024){65}
        val bytes="d7:comment${comment.size}:".toByteArray()+comment+"4:infod6:lengthi1e4:name1:xee".toByteArray()
        val parsed=BencodedTorrentManifest.parse(TorrentDescriptorBudget.read(bytes.inputStream()))
        assertEquals("x",parsed.name);assertEquals(1L,parsed.files.single().size)
    }
    @Test fun descriptorAdmissionTracksAvailableHeap(){
        assertTrue(TorrentDescriptorBudget.allows(9L*1024*1024,128L*1024*1024))
        assertFalse(TorrentDescriptorBudget.allows(9L*1024*1024,32L*1024*1024))
    }
}
