package com.azrael.pixivdumpsync

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class RemoteOriginalReceiptTest {
    private val url="https://example.com/image.png"
    private val folder="/Art/Artworks"
    private fun records(id:String="1",address:String=url,destination:String=folder)=
        JSONObject().put("data",JSONObject().put("list",JSONArray().put(
            JSONObject().put("task_id",id).put("url",address).put("upload_to",destination))))
    @Test fun missingTaskIdRequiresExactUrlAndFolder(){
        assertTrue(TeraBoxRemoteOriginals.matchingTask(records(),null,url,folder))
        assertFalse(TeraBoxRemoteOriginals.matchingTask(records(destination="/Other"),null,url,folder))
        assertFalse(TeraBoxRemoteOriginals.matchingTask(records(address="https://example.com/other.png"),null,url,folder))
        assertFalse(TeraBoxRemoteOriginals.matchingTask(records(destination=""),null,url,folder))
    }
    @Test fun returnedTaskIdCannotOverrideContradictoryEvidence(){
        assertTrue(TeraBoxRemoteOriginals.matchingTask(records(),"1",url,folder))
        assertFalse(TeraBoxRemoteOriginals.matchingTask(records(),"2",url,folder))
        assertFalse(TeraBoxRemoteOriginals.matchingTask(records(destination="/Other"),"1",url,folder))
        assertFalse(TeraBoxRemoteOriginals.matchingTask(records(address="https://example.com/other.png"),"1",url,folder))
    }
}
