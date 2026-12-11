package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusNativeWorkingSourceTest {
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
