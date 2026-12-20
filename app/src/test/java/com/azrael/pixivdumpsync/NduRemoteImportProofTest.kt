package com.azrael.pixivdumpsync

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NduRemoteImportProofTest {
    private val path="/Picked/movie.mp4"
    private val id=9_007_199_254_740_993L
    private val seconds=1_800_000_000L
    private val md5="ab".repeat(16)

    private fun observed()=JSONObject().put("path",path).put("isdir",0).put("fs_id",id.toString())
        .put("size",4097).put("server_mtime",seconds).put("md5",md5)
    private fun receipt()=NduRemoteReceipt(path,4097,id,md5.uppercase(),1L,seconds)

    @Test fun exactBrowserProofRetainsObjectExtentTimeAndDigestForReopen(){
        val admitted=NduRemoteImportProof.pin(receipt(),observed())
        assertEquals(id,admitted.objectId)
        assertEquals(4097L,admitted.size)
        assertEquals(seconds*1000L,admitted.modified)
        assertEquals(md5,admitted.md5)
        val reopened=NduRemoteImportProof.retained("browser-A","browser-A",path,4097,id,seconds,md5)
        assertEquals(admitted.suffix(),reopened!!.suffix())
        assertThrows(IOException::class.java){reopened.requireDetails(observed().put("fs_id",(id-1).toString()))}
    }

    @Test fun aReadableSameLengthPathDoesNotProveTheImportedOriginal(){
        for(candidate in listOf(observed().put("fs_id",(id-1).toString()),
            observed().put("path","/Picked/other.mp4"),observed().put("server_mtime",seconds+1),
            observed().put("md5","cd".repeat(16)),observed().put("size",4096))){
            assertThrows(IOException::class.java){NduRemoteImportProof.pin(receipt(),candidate)}
        }
    }

    @Test fun legacyOrRemappedHistoryDoesNotAcquireAReplacementUri(){
        assertNull(NduRemoteImportProof.retained("browser-A",null,path,4097,id,seconds,md5))
        assertNull(NduRemoteImportProof.retained("browser-B","browser-A",path,4097,id,seconds,md5))
        assertNull(NduRemoteImportProof.retained("browser-A","browser-A",path,4097,id,0,md5))
        assertNull(NduRemoteImportProof.retained("browser-A","browser-A",path,4097,id,seconds,"bad"))
    }

    @Test fun postReadChecksumIsRetainedOnlyForTheSamePinnedObject(){
        val partial=receipt().copy(remoteMd5=null)
        val before=NduRemoteImportProof.pin(partial,observed().apply{remove("md5")})
        assertNull(before.md5)
        val confirmed=NduRemoteImportProof.confirm(before,observed().put("md5",md5.uppercase()))
        assertEquals(md5,confirmed.md5)
        val restored=NduRemoteImportProof.retained("browser-A","browser-A",path,4097,id,
            confirmed.modified/1000L,confirmed.md5)
        assertEquals(confirmed.suffix(),restored!!.suffix())
        assertNull(NduRemoteImportProof.confirm(before,observed().put("md5","opaque")).md5)
        for(candidate in listOf(observed().put("fs_id",(id-1).toString()),
            observed().put("server_mtime",seconds+1),observed().put("size",4096),
            observed().put("path","/Picked/different.mp4"))){
            assertThrows(IOException::class.java){NduRemoteImportProof.confirm(before,candidate)}
        }
        assertThrows(IOException::class.java){
            NduRemoteImportProof.confirm(confirmed,observed().put("md5","cd".repeat(16)))
        }
    }

    @Test fun missingPublisherTimeCanOnlyBeFilledFromTheExactObject(){
        val partial=receipt().copy(remoteModifiedSeconds=0,remoteMd5=null)
        val pinned=NduRemoteImportProof.pin(partial,observed())
        assertEquals(seconds*1000L,pinned.modified)
        assertEquals(md5,pinned.md5)
        assertThrows(IOException::class.java){NduRemoteImportProof.pin(partial,observed().put("fs_id",(id-1).toString()))}
        assertThrows(IOException::class.java){NduRemoteImportProof.pin(partial,observed().put("server_mtime",0))}
    }
}
