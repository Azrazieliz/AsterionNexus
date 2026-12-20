package com.asterion.nexus

import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*

class NexusCloudObservationTest {
    private val sha="a".repeat(32)
    private val entry=NexusCorpusInventory.Entry(0,"id",12,"/a.txt",10,sha,"text/plain","revision","a.txt",1234)
    private fun metadata()=JSONObject().put("path","/a.txt").put("isdir",0).put("fs_id",12)
        .put("size",10).put("md5",sha).put("server_mtime",1234)
    @Test fun exactObservationCanReuseVerifiedBytes(){
        NexusCloudObservation.requireExact(entry,metadata(),true)
    }
    @Test fun aMatchingChecksumIsNotTheWholeSourceRevision(){
        for(details in listOf(metadata().put("server_mtime",1235),metadata().put("path","/moved.txt"),metadata().put("fs_id",13))){
            assertThrows(NexusCorpusProtocol.Denied::class.java){NexusCloudObservation.requireExact(entry,details,true)}
        }
    }
    @Test fun retainedBytesNeedLiveIdentityAndAnExistingDigest(){
        val digest="b".repeat(64)
        assertEquals(digest,NexusCloudObservation.retainedByteIdentity(entry,metadata(),digest))
        assertNull(NexusCloudObservation.retainedByteIdentity(entry,metadata(),null))
        assertNull(NexusCloudObservation.retainedByteIdentity(entry,metadata(),sha))
        assertNull(NexusCloudObservation.retainedByteIdentity(entry.copy(md5=""),metadata(),digest))
        assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusCloudObservation.retainedByteIdentity(entry,metadata().put("server_mtime",1235),digest)
        }
        assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusCloudObservation.retainedByteIdentity(entry,metadata().put("md5","c".repeat(32)),digest)
        }
    }
    @Test fun quotedRemoteObjectsCannotBeRoundedIntoAnAdjacentSource(){
        val observed=entry.copy(fsId=9_007_199_254_740_993L)
        val actual=metadata().put("fs_id","9007199254740993")
        val pin=NexusCloudObservation.pin(observed,actual,true)!!
        assertEquals(observed.fsId,pin.objectId)
        assertEquals(observed.modified*1000L,pin.modified)
        assertEquals(sha,pin.md5)
        for(invalid in listOf("9007199254740992","9007199254740993.0",9_007_199_254_740_993.0)){
            assertThrows(NexusCorpusProtocol.Denied::class.java){
                NexusCloudObservation.pin(observed,metadata().put("fs_id",invalid),true)
            }
        }
        assertThrows(java.io.IOException::class.java){pin.requireDetails(actual.put("server_mtime",1235))}
    }
    @Test fun noClockDoesNotCreateAPathOnlyBytePin(){
        val previous=entry.copy(modified=-1,md5="")
        val incomplete=metadata().put("server_mtime",JSONObject.NULL)
        NexusCloudObservation.requireExact(previous,incomplete,false)
        assertNull(NexusCloudObservation.pin(previous,incomplete,false))
        val bound=NexusCloudObservation.pin(previous,metadata(),false)!!
        assertEquals(1_234_000L,bound.modified)
        assertEquals(sha,bound.md5)
        assertThrows(java.io.IOException::class.java){bound.requireDetails(incomplete)}
    }
    @Test fun signedSnapshotSeekNeverMovesItsClockEvenWhenTheChecksumStillMatches(){
        val fsId=9_007_199_254_740_993L
        fun row()=metadata().put("fs_id",fsId.toString()).put("md5",sha.uppercase())
        val pinned=NexusCloudObservation.retainedRevision(entry.path,fsId,entry.bytes,sha,row())!!
        assertEquals(fsId,pinned.objectId)
        assertEquals(1_234_000L,pinned.modified)
        assertEquals(sha,pinned.md5)
        assertSame(pinned,NexusCloudObservation.retainedRevision(entry.path,fsId,entry.bytes,sha,row(),pinned))
        for(changed in listOf(row().put("server_mtime",1235),row().put("server_mtime",JSONObject.NULL),
                row().put("fs_id","9007199254740992"),row().put("path","/moved.txt"),row().put("isdir",1),
                row().put("size",entry.bytes+1),row().put("md5","c".repeat(32)))){
            val failure=assertThrows(NexusCorpusProtocol.Denied::class.java){
                NexusCloudObservation.retainedRevision(entry.path,fsId,entry.bytes,sha,changed,pinned)
            }
            assertEquals("STALE",failure.code)
        }
    }

    @Test fun signedSnapshotWithNoClockCannotProduceARemoteByteSelection(){
        for(clock in listOf(JSONObject.NULL,0,-1,"9000000000000000000")){
            assertNull(NexusCloudObservation.retainedRevision(entry.path,entry.fsId,entry.bytes,sha,
                metadata().put("server_mtime",clock)))
        }
        assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusCloudObservation.retainedRevision(entry.path,entry.fsId,entry.bytes,"",metadata())
        }
    }

    @Test fun evictedCorpusSeeksUseTheSameConcreteProviderObjectAndClock(){
        val fsId=9_007_199_254_740_993L
        fun row()=metadata().put("fs_id",fsId.toString())
        val pinned=NexusCloudObservation.retainedRevision(entry.path,fsId,entry.bytes,sha,row())!!
        val events=mutableListOf<String>()
        for(offset in listOf(5L,0L,8L)){
            val bytes=NexusCloudObservation.readRetainedRange(pinned,offset,2,{selection->
                assertSame(pinned,NexusCloudObservation.retainedRevision(entry.path,fsId,entry.bytes,sha,row(),selection))
                events.add("checked")
            }){path,position,count,length,selection->
                assertEquals(entry.path,path)
                assertEquals(offset,position)
                assertEquals(2,count)
                assertEquals(entry.bytes,length)
                assertSame(pinned,selection)
                events.add("read")
                byteArrayOf(1,2)
            }
            assertArrayEquals(byteArrayOf(1,2),bytes)
        }
        assertEquals(List(3){listOf("checked","read","checked")}.flatten(),events)
    }

    @Test fun evictedCorpusDoesNotReturnACompleteBlockAfterTheLiveClockChanges(){
        var actual=metadata()
        val pinned=NexusCloudObservation.retainedRevision(entry.path,entry.fsId,entry.bytes,sha,actual)!!
        fun verify(selection:com.openlocal.office.core.FgCloudRevision.Selection){
            NexusCloudObservation.retainedRevision(entry.path,entry.fsId,entry.bytes,sha,actual,selection)
        }
        val failure=assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusCloudObservation.readRetainedRange(pinned,4L,2,::verify){_,_,_,_,_->
                actual=actual.put("server_mtime",1235)
                byteArrayOf(1,2)
            }
        }
        assertEquals("STALE",failure.code)
        assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusCloudObservation.readRetainedRange(pinned,4L,2,::verify){_,_,_,_,_->
                error("a stale receipt must not open another response")
            }
        }
    }

    @Test fun evictedCorpusDiscardsTruncationOrRevocationBeforePublishingABlock(){
        val pinned=NexusCloudObservation.retainedRevision(entry.path,entry.fsId,entry.bytes,sha,metadata())!!
        val shortRange=assertThrows(NexusCorpusProtocol.Denied::class.java){
            NexusCloudObservation.readRetainedRange(pinned,4L,2,{}){_,_,_,_,_->byteArrayOf(1)}
        }
        assertEquals("INTEGRITY",shortRange.code)
        var allowed=true
        assertThrows(SecurityException::class.java){
            NexusCloudObservation.readRetainedRange(pinned,4L,2,{if(!allowed)throw SecurityException("revoked")}){
                _,_,_,_,_->allowed=false;byteArrayOf(1,2)
            }
        }
    }

    @Test fun signedSnapshotSeekCannotReadAnOldBufferedBlockAfterAProvenClockChange(){
        var actual=metadata()
        val pinned=NexusCloudObservation.retainedRevision(entry.path,entry.fsId,entry.bytes,sha,actual)!!
        val window=NexusOriginalRange.SnapshotWindow(entry.bytes,4)
        val output=ByteArray(2)
        val fetched=mutableListOf<Long>()
        fun exact(selection:com.openlocal.office.core.FgCloudRevision.Selection) {
            NexusCloudObservation.retainedRevision(entry.path,entry.fsId,entry.bytes,sha,actual,selection)
        }
        fun read(offset:Long)=window.read(offset,output.size,output,{},{exact(pinned)}){position,wanted->
            NexusCloudObservation.readRetainedRange(pinned,position,wanted,::exact){path,at,count,length,selected->
                assertEquals(entry.path,path)
                assertEquals(entry.bytes,length)
                assertSame(pinned,selected)
                fetched.add(at)
                ByteArray(count){ (at+it).toByte() }
            }
        }
        assertEquals(2,read(0L))
        assertEquals(2,read(2L)) // second read is served by the verified block
        assertEquals(listOf(0L),fetched)
        actual=metadata().put("server_mtime",1235)
        assertEquals("STALE",assertThrows(NexusCorpusProtocol.Denied::class.java){read(4L)}.code)
        // The signed snapshot and durable proof still look identical. Even
        // restoring metadata cannot revive this rejected open descriptor.
        actual=metadata()
        assertEquals("STALE",assertThrows(NexusCorpusProtocol.Denied::class.java){read(0L)}.code)
        assertEquals(listOf(0L),fetched)
    }

    @Test fun aTransientRangeErrorDiscardsBufferedBytesButAllowsAnExactRetry(){
        val window=NexusOriginalRange.SnapshotWindow(entry.bytes,4)
        val output=ByteArray(2)
        val fetched=mutableListOf<Long>()
        var unavailable=false
        fun read(offset:Long)=window.read(offset,output.size,output,{},{}){position,wanted->
            fetched.add(position)
            if(unavailable)throw java.io.IOException("No provider response")
            ByteArray(wanted){(position+it).toByte()}
        }
        assertEquals(2,read(0L))
        unavailable=true
        assertThrows(java.io.IOException::class.java){read(4L)}
        unavailable=false
        assertEquals(2,read(0L))
        assertEquals(listOf(0L,4L,0L),fetched)
    }

    @Test fun theTailOfAnAlreadyBufferedOriginalStillConfirmsTheExactClock(){
        val pinned=NexusCloudObservation.retainedRevision(entry.path,entry.fsId,entry.bytes,sha,metadata())!!
        val window=NexusOriginalRange.SnapshotWindow(entry.bytes,4)
        val output=ByteArray(2)
        var actual=metadata()
        var reads=0
        fun exact(selection:com.openlocal.office.core.FgCloudRevision.Selection){
            NexusCloudObservation.retainedRevision(entry.path,entry.fsId,entry.bytes,sha,actual,selection)
        }
        fun read(offset:Long)=window.read(offset,output.size,output,{},{exact(pinned)}){at,count->
            NexusCloudObservation.readRetainedRange(pinned,at,count,::exact){_,_,bytes,_,_->
                reads++
                ByteArray(bytes)
            }
        }
        assertEquals(2,read(6L)) // buffers bytes 6–9, without yet serving the tail
        actual=metadata().put("server_mtime",1235)
        assertEquals("STALE",assertThrows(NexusCorpusProtocol.Denied::class.java){read(8L)}.code)
        assertEquals(1,reads)
        assertEquals("STALE",assertThrows(NexusCorpusProtocol.Denied::class.java){read(6L)}.code)
    }

    @Test fun aRevokedSnapshotCannotUseBufferedBytesWhenAuthorizationReturns(){
        val window=NexusOriginalRange.SnapshotWindow(entry.bytes,4)
        val output=ByteArray(2)
        assertEquals(2,window.read(0,2,output,{},{}){_,size->ByteArray(size)})
        val first=assertThrows(NexusCorpusProtocol.Denied::class.java){
            window.guarded{throw NexusCorpusProtocol.Denied("REVOKED","Snapshot ended")}
        }
        assertEquals("REVOKED",first.code)
        assertThrows(NexusCorpusProtocol.Denied::class.java){
            window.read(0,2,output,{error("The lease must be reopened")},{}){_,_->error("No retry")}
        }
    }

    @Test fun ordinaryUnknownChecksumDoesNotBecomeVerified(){
        val unknown=entry.copy(md5="")
        NexusCloudObservation.requireExact(unknown,metadata(),false)
        assertThrows(NexusCorpusProtocol.Denied::class.java){NexusCloudObservation.requireExact(unknown,metadata(),true)}
    }
}
