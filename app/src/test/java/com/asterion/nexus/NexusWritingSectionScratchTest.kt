package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusWritingSectionScratchTest {
    @get:Rule val folder=TemporaryFolder()
    private val p=NexusCorpusProtocol
    private val text="始まり 🌱, café, suite. "
    private val bytes=p.utf8(text)
    private fun proof()=JSONObject().put("literalSha256",p.digest(text)).put("bytes",bytes.size)
        .put("capturedSha256","a".repeat(64)).put("operationDigest","b".repeat(64))
        .put("owner","c".repeat(64)).put("sectionKey","d".repeat(64)).put("complete",true)
    private val scratch=NexusWritingSectionScratch

    @Test fun exactBoundNativeLiteralRestoresMissingAndCorruptedPrivateScratch(){
        val base=folder.newFolder().canonicalFile
        val receipt=proof()
        val path=scratch.location(base,receipt.getString("literalSha256"))
        for(missing in listOf(true,false)){
            if(!missing)path.writeBytes(bytes.clone().apply{this[lastIndex]=0})
            assertFalse(scratch.retained(base,receipt){})
            scratch.requireReproduction(receipt,proof())
            var admitted=0L
            var hasSync=false
            scratch.store(base,receipt,bytes,{},admit={admitted=it},
                replacePrivate={require(!missing&&it==path)},syncDirectory={hasSync=true})
            assertEquals(bytes.size.toLong(),admitted)
            assertTrue(hasSync)
            assertTrue(scratch.retained(base,receipt){})
            assertArrayEquals(bytes,path.readBytes())
        }
        scratch.store(base,receipt,bytes,{},admit={fail("Exact retained scratch must not be rewritten")},
            replacePrivate={},syncDirectory={})
    }

    @Test fun changedNativeOperationOrIncorrectUtf8DoesNotReplaceAnyProgress(){
        val base=folder.newFolder().canonicalFile
        val receipt=proof()
        val path=scratch.location(base,receipt.getString("literalSha256"))
        val earlier=bytes.copyOf(5)
        path.writeBytes(earlier)
        assertThrows(IllegalArgumentException::class.java){
            scratch.requireReproduction(receipt,proof().put("operationDigest","e".repeat(64)))
        }
        val mismatch=bytes.clone().apply{this[0]=0}
        assertThrows(IllegalArgumentException::class.java){
            scratch.store(base,receipt,mismatch,{},{},{fail("A mismatched replay cannot replace the original")},{})
        }
        assertArrayEquals(earlier,path.readBytes())
        assertArrayEquals(arrayOf(path.name),base.list())
    }

    @Test fun cancellationBeforeAtomicRepairLeavesTheOriginalPrivateStageRecoverable(){
        val base=folder.newFolder().canonicalFile
        val receipt=proof()
        val path=scratch.location(base,receipt.getString("literalSha256"))
        val prefix=bytes.copyOf(4)
        path.writeBytes(prefix)
        var calls=0
        assertThrows(IllegalStateException::class.java){
            scratch.store(base,receipt,bytes,{
                if(++calls==4)error("Stop before replacing the stage")
            },{},{fail("Cancelled work must not replace the original")},{})
        }
        assertArrayEquals(prefix,path.readBytes())
        assertArrayEquals(arrayOf(path.name),base.list())
        scratch.store(base,receipt,bytes,{},{},{},{})
        assertArrayEquals(bytes,path.readBytes())
    }
}
