package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusNativeWorkingSourceTest {
    @Test fun equalBytesAtASizeOnlyCloudUriDoNotProveTheSameObject(){
        fun observation(account:String="A",id:Long=10L,seconds:Long=1_700_000_000L)=
            NexusNativeWorkingSource.cloudRecord(NexusViewerOriginalPin().bind(account,"/file",64L,null,
                JSONObject().put("isdir",0).put("path","/file").put("fs_id",id)
                    .put("size",64L).put("server_mtime",seconds)))
        val receipt=JSONObject().put("bytes",64L)
        NexusNativeWorkingSource.requireCloud(receipt,null)
        assertTrue(runCatching{NexusNativeWorkingSource.requireCloud(receipt,observation())}.isFailure)
        receipt.put("cloudRevision",observation())
        NexusNativeWorkingSource.requireCloud(receipt,observation())
        for(changed in listOf(null,observation("B"),observation(id=11L),observation(seconds=1_700_000_001L),
            observation().put("path","/other"),observation().put("md5","a".repeat(32)))){
            assertTrue(runCatching{NexusNativeWorkingSource.requireCloud(receipt,changed)}.isFailure)
        }
        receipt.put("bytes",63L)
        assertTrue(runCatching{NexusNativeWorkingSource.requireCloud(receipt,observation())}.isFailure)
    }

    @Test fun cannotRetargetAWorkingSessionByReusingTheBaselineName(){
        val initial=JSONObject().put("version",1).put("profile","E09").put("namespace","owner")
            .put("baseline","a".repeat(64)).put("uri","content://cloud/account-A/file")
            .put("bytes",64).put("sha256","b".repeat(64))
        NexusNativeWorkingSource.requireSame(null,initial)
        NexusNativeWorkingSource.requireSame(initial,JSONObject(initial.toString()))
        for((field,value) in listOf("profile" to "K07","namespace" to "different",
            "baseline" to "d".repeat(64),"uri" to "content://cloud/account-B/file",
            "bytes" to 65,"sha256" to "c".repeat(64))){
            val changed=JSONObject(initial.toString()).put(field,value)
            assertTrue(runCatching{NexusNativeWorkingSource.requireSame(initial,changed)}.isFailure)
        }
    }
}
