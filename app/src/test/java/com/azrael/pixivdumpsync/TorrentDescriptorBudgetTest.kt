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

    @Test fun deepValidDescriptorAndV2FileTreeUseHeapNotRecursiveStack(){
        val hash=java.security.MessageDigest.getInstance("SHA-256").digest(byteArrayOf(123))
        val tail="d0:d6:lengthi1e11:pieces root32:".toByteArray()+hash+"ee".toByteArray()
        val pathDepth=100
        val tree=("d1:n".repeat(pathDepth)).toByteArray()+tail+"e".repeat(pathDepth).toByteArray()
        val descriptor="d4:infod9:file tree".toByteArray()+tree+"12:meta versioni2e4:name4:deep12:piece lengthi16384ee12:piece layersdee".toByteArray()
        val parsed=BencodedTorrentManifest.parse(descriptor)
        assertEquals(List(pathDepth){"n"}.joinToString("/"),parsed.files.single().path)
        assertEquals(1L,parsed.files.single().size)
        // Unknown publisher metadata may nest far beyond native thread
        // stack capacity, while the actual raw info hash stays exact.
        val info="d6:lengthi1e4:name1:xe".toByteArray()
        val nested="d7:comment".toByteArray()+"l".repeat(4096).toByteArray()+"i1e".toByteArray()+"e".repeat(4096).toByteArray()+"4:info".toByteArray()+info+"e".toByteArray()
        val expected=java.security.MessageDigest.getInstance("SHA-1").digest(info).joinToString(""){"%02x".format(it)}
        assertEquals(expected,BencodedTorrentManifest.parse(nested).v1)
    }
    @Test fun descriptorAdmissionTracksAvailableHeap(){
        assertTrue(TorrentDescriptorBudget.allows(9L*1024*1024,128L*1024*1024))
        assertFalse(TorrentDescriptorBudget.allows(9L*1024*1024,32L*1024*1024))
    }
}
