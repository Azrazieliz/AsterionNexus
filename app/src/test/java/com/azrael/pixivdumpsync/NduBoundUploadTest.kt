package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class NduBoundUploadTest {
    @Test fun replacementRetainsRejectedAcknowledgementsAndRequiresDistinctProviderId(){
        val plan=NduBoundUpload.scan(ByteArrayInputStream("abcdefghijkl".toByteArray()),12,4,{false})
        val binding="test-binding"
        val first=NduBoundUpload.initial(plan,binding,"old-id").apply{
            getJSONArray("parts").put(plan.parts.first().md5)
        }
        val oldSnapshot=first.toString()
        assertFalse(NduBoundUpload.mayRenegotiate(first,"Upload part",-6))
        assertFalse(NduBoundUpload.mayRenegotiate(first,"Precreate",99))
        assertTrue(runCatching{NduBoundUpload.replacement(first,plan,binding,"old-id","old-id","Upload part",99)}.isFailure)
        val next=NduBoundUpload.replacement(first,plan,binding,"old-id","new-id","Upload part",99)
        assertEquals(oldSnapshot,first.toString())
        assertEquals("new-id",next.getString("uploadId"));assertEquals(0,next.getJSONArray("parts").length())
        val retired=next.getJSONArray("retired").getJSONObject(0)
        assertEquals(plan.parts.first().md5,retired.getJSONArray("parts").getString(0))
        assertEquals(99,retired.getInt("code"))
        assertTrue(runCatching{NduBoundUpload.replacement(next,plan,binding,"new-id","old-id","Finalize upload",99)}.isFailure)
        val migrated=NduBoundUpload.validateState(org.json.JSONObject(oldSnapshot).apply{put("version",1);remove("retired")},plan,binding)
        assertEquals(1,migrated.getJSONArray("parts").length());assertEquals(0,migrated.getJSONArray("retired").length())
        val third=NduBoundUpload.replacement(next,plan,binding,"new-id","third-id","Finalize upload",99)
        val fourth=NduBoundUpload.replacement(third,plan,binding,"third-id","fourth-id","Upload part",99)
        assertFalse(NduBoundUpload.mayRenegotiate(fourth,"Upload part",99))
        assertTrue(runCatching{NduBoundUpload.validateState(first,plan,"foreign-binding")}.isFailure)
    }
    @Test fun lostMoveReplyReconcilesOnlyAnActualFinalObservation(){
        var observed:String?=null;var moves=0
        val proof=com.asterion.nexus.NexusCloudPublication.reconcileMove({observed},{
            moves++;observed="actual-final";throw java.io.IOException("lost reply")
        },{})
        assertEquals("actual-final",proof);assertEquals(1,moves)
        assertEquals("actual-final",com.asterion.nexus.NexusCloudPublication.reconcileMove({observed},{moves++},{}))
        assertEquals(1,moves)
        assertTrue(runCatching{com.asterion.nexus.NexusCloudPublication.reconcileMove<String>({null},
            {throw java.io.IOException("lost reply")},{})}.isFailure)
        assertTrue(runCatching{com.asterion.nexus.NexusCloudPublication.reconcileMove<String>({throw java.io.IOException("unknown destination")},
            {moves++},{})}.isFailure)
        assertEquals(1,moves)
    }
    @Test fun exactManifestRetainsAllPartAndWholeIdentities(){
        val bytes="abcdefghijkl".toByteArray()
        val p=NduBoundUpload.scan(ByteArrayInputStream(bytes),12,5,{false})
        assertEquals(listOf(5,5,2),p.parts.map{it.bytes})
        assertEquals(NduTeraboxClient.partHashes(bytes),p.md5)
        assertEquals(NduTeraboxClient.partHashes("abcde".toByteArray()),p.parts.first().md5)
        NduBoundUpload.verifyStream(ByteArrayInputStream(bytes),p){false}
        val copied=ByteArrayOutputStream()
        NduBoundUpload.copyPart(ByteArrayInputStream(bytes),copied,p.parts.first()){false}
        assertArrayEquals("abcde".toByteArray(),copied.toByteArray())
    }
    @Test fun onlyAConfirmedSizeOrDigestDifferenceIdentifiesAnOccupiedPhoneName(){
        val hash="a".repeat(32)
        fun different(size:Long,digest:String)=NduRemoteProof.differentOriginal(
            107L,hash,NduRemoteProof.FileMetadata(size,31L,0L),digest)
        assertFalse(different(107L,hash.uppercase()))
        assertFalse(different(107L,""))
        assertFalse(different(107L,"unknown"))
        assertFalse(different(107L,"x".repeat(32)))
        assertTrue(different(107L,"b".repeat(32)))
        assertTrue(different(106L,""))
        assertTrue(different(108L,hash))
    }
    @Test fun identicalPrefixCannotStandInForCompleteCloudReadback(){
        val bytes=ByteArray(16384){(it%251).toByte()}
        val plan=NduBoundUpload.scan(ByteArrayInputStream(bytes),bytes.size.toLong(),4096,{false})
        val differentTail=bytes.clone().also{it[12000]=(it[12000].toInt() xor 1).toByte()}
        assertArrayEquals(bytes.copyOf(4096),differentTail.copyOf(4096))
        assertTrue(runCatching{NduBoundUpload.verifyStream(ByteArrayInputStream(differentTail),plan){false}}.isFailure)
    }
    @Test fun readPositionsAreNotReceiptsAndNeverAdvanceAcrossABadPart(){
        val bytes="abcdefghijkl".toByteArray()
        val measured=mutableListOf<Long>()
        val plan=NduBoundUpload.scan(ByteArrayInputStream(bytes),12,5,{false}){measured.add(it)}
        assertEquals(listOf(5L,10L,12L),measured)
        measured.clear()
        val changed=bytes.clone().also{it[6]=0}
        assertTrue(runCatching{
            NduBoundUpload.verifyMeasured(ByteArrayInputStream(changed),plan,{false}){measured.add(it)}
        }.isFailure)
        assertEquals(listOf(5L),measured)
        measured.clear()
        assertTrue(runCatching{
            NduBoundUpload.verifyMeasured(ByteArrayInputStream(bytes+1.toByte()),plan,{false}){measured.add(it)}
        }.isFailure)
        assertEquals(listOf(5L,10L,12L),measured)
    }
    @Test fun mutationShortReadExcessAndCancellationCannotReceiveProof(){
        val bytes="abcdef".toByteArray()
        val p=NduBoundUpload.scan(ByteArrayInputStream(bytes),6,3,{false})
        for(changed in listOf("abcxef","abcde","abcdefg"))
            assertTrue(runCatching{NduBoundUpload.verifyStream(ByteArrayInputStream(changed.toByteArray()),p){false}}.isFailure)
        assertTrue(runCatching{NduBoundUpload.scan(ByteArrayInputStream(bytes),6,3,{true})}.isFailure)
        assertTrue(runCatching{NduBoundUpload.scan(ByteArrayInputStream(bytes),6,3,{false},"0".repeat(64))}.isFailure)
    }
    @org.junit.Test fun folderPinnedUploadUsesTheSameExactStageAsPublication(){
        val sha="a".repeat(64)
        val name=NduBoundUpload.folderStageName(42L,sha,"chapter.jpg")
        org.junit.Assert.assertEquals(name,com.asterion.nexus.NexusCloudPublication.pinnedStageName(42L,sha,"chapter.jpg"))
        NduBoundUpload.requireStageName(name,sha,42L,"chapter.jpg")
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java){
            NduBoundUpload.requireStageName(name,sha,43L,"chapter.jpg")
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java){
            NduBoundUpload.requireStageName(name,sha,42L,"different.jpg")
        }
    }
    @org.junit.Test fun operationRootAndExactFinalNamesRemainAccountScoped(){
        val sha="a".repeat(64)
        val op="b".repeat(64)
        val root=NduBoundUpload.operationStageName(0L,sha,"chapter..final.pdf",op)
        org.junit.Assert.assertEquals("/"+root,NduTeraboxClient.operationPath("/",root))
        org.junit.Assert.assertEquals("/books/"+root,NduTeraboxClient.operationPath("/books",root))
        org.junit.Assert.assertNotEquals(root,NduBoundUpload.operationStageName(1L,sha,"chapter..final.pdf",op))
        org.junit.Assert.assertNotEquals(root,NduBoundUpload.operationStageName(0L,sha,"chapter..final.pdf","c".repeat(64)))
    }
}
