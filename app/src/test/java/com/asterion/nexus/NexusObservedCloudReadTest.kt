package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusObservedCloudReadTest {
    private val sha="a".repeat(64)
    private val md5="b".repeat(32)
    private val fs=9_007_199_254_740_993L
    private val account="11111111-2222-3333-4444-555555555555"
    private val clock=1_798_000_000L
    private val mime="image/png"
    private val sourcePath="/originals/page.png"
    private val id="terabox:"+NexusCorpusProtocol.digest(account)+":"+fs
    private val collection="12345678-4321-1234-5432-123456789012"
    private val inventory="12345678-4321-1234-5432-987654321012"
    private val scope=NexusCorpusConsent.Scope(collection,"fixture",sha,"terabox",account,"/",
        listOf("library_read"),true,Long.MAX_VALUE,true)
    private fun e(time:Long=clock):NexusCorpusInventory.Entry=NexusCorpusInventory.Entry(0,id,fs,sourcePath,211L,md5,mime,
        NexusCorpusProtocol.digest(id+":211:"+md5+":"+time+":"+sourcePath),"page.png",time)
    private val captured=e()
    private val witness=NexusObservedCloudRead.Witness(inventory,captured.revision)
    private val source=NexusCorpusSnapshots.Source(0,JSONObject().put("assetId",id).put("originalBytes",211L)
        .put("originalSha256",sha).put("mime",mime),"terabox",account,fs,sourcePath,md5,0)
    private fun live(time:Long)=JSONObject().put("path",sourcePath).put("isdir",0).put("fs_id",fs.toString())
        .put("size",211L).put("md5",md5).put("server_mtime",time)
    private fun pin()=NexusObservedCloudRead.pin(witness,scope,scope,captured,source,sha)

    @Test fun firstLiveOpenIsAlreadyBoundToTheIndependentlyObservedProviderClock(){
        val exact=pin()
        assertEquals(fs,exact.objectId)
        assertSame(exact,NexusCloudObservation.retainedRevision(sourcePath,fs,211L,md5,live(clock),exact))
        val next=live(clock+1)
        // The ordinary legacy read still opens by pinning its first usable
        // live clock; the observed training source is narrower at the same path.
        assertNotNull(NexusCloudObservation.retainedRevision(sourcePath,fs,211L,md5,next))
        val rejected=assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusCloudObservation.retainedRevision(sourcePath,fs,211L,md5,next,exact)
        }
        assertEquals("STALE",rejected.code)
    }

    @Test fun durableWitnessCannotRetargetToSuccessorOrInventMissingClock(){
        for(candidate in listOf(e(clock+1),captured.copy(modified=clock+1),captured.copy(fsId=fs-1))){
            assertThrows(NexusCorpusProtocol.Denied::class.java){
                NexusObservedCloudRead.pin(witness,scope,scope,candidate,source,sha)
            }
        }
        val missing=e(-1)
        assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusObservedCloudRead.pin(witness.copy(revision=missing.revision),scope,scope,missing,source,sha)
        }
    }

    @Test fun existingOwnerReceiptRequiresSameSourceAndVerifiedBytes(){
        assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusObservedCloudRead.pin(witness,scope.copy(account="aaaaaaaa-2222-3333-4444-555555555555"),scope,captured,source,sha)
        }
        assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusObservedCloudRead.pin(witness,scope,scope,captured,source.copy(path="/other/page.png"),sha)
        }
        assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusObservedCloudRead.pin(witness,scope,scope,captured,source,null)
        }
        assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusObservedCloudRead.pin(witness,scope,scope,captured,source,"c".repeat(64))
        }
    }

    @Test fun discardedCloudPrefixCannotBeReplayedAgainstAnotherLiveClock(){
        val exact=pin()
        var revision=clock
        fun verify(p:com.openlocal.office.core.FgCloudRevision.Selection) {
            NexusCloudObservation.retainedRevision(sourcePath,fs,211L,md5,live(revision),p)
        }
        assertArrayEquals(byteArrayOf(1,2),NexusCloudObservation.readRetainedRange(exact,0,2,::verify){_,_,_,_,_->byteArrayOf(1,2)})
        assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusCloudObservation.readRetainedRange(exact,2,2,::verify){_,_,_,_,_->revision++;byteArrayOf(3,4)}
        }
        assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusCloudObservation.readRetainedRange(exact,2,2,::verify){_,_,_,_,_->error("A successor must not supply a resumed range")}
        }
        revision=clock
        assertArrayEquals(byteArrayOf(3,4),NexusCloudObservation.readRetainedRange(pin(),2,2,::verify){_,_,_,_,_->byteArrayOf(3,4)})
    }
}
