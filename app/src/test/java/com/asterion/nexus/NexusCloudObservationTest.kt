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
    @Test fun ordinaryUnknownChecksumDoesNotBecomeVerified(){
        val unknown=entry.copy(md5="")
        NexusCloudObservation.requireExact(unknown,metadata(),false)
        assertThrows(NexusCorpusProtocol.Denied::class.java){NexusCloudObservation.requireExact(unknown,metadata(),true)}
    }
}
