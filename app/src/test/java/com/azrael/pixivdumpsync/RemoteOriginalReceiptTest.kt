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
    @Test fun cloudImportKeepsTheExactPublisherFilename(){
        assertEquals("原画 episode+01.PNG",TeraBoxRemoteOriginals.safeName(
            "https://example.com/archive/%E5%8E%9F%E7%94%BB%20episode+01.PNG?edition=2"))
        val longName="収録"+"a".repeat(163)+".png"
        assertEquals(longName,TeraBoxRemoteOriginals.safeName("https://example.com/"+longName))
    }
    @Test fun cloudImportRejectsAmbiguousLeafInsteadOfRenamingIt(){
        listOf("archive%2Foriginal.png","archive%5Coriginal.png","%20original.png","invalid%C0%AF.png",
            "bad%00name.png","name%2E%2E.png","a".repeat(181)+".png").forEach{leaf->
            assertThrows(IllegalArgumentException::class.java){
                TeraBoxRemoteOriginals.safeName("https://example.com/archive/"+leaf)
            }
        }
    }
    @Test fun submittedImportKeepsProviderDeadlineInsteadOfPollingTooSoon(){
        val now=1_000_000L
        val deadline=now+15*60_000
        assertEquals(deadline,TeraBoxRemoteOriginals.retryDeadline(now,30_000L,true,true,deadline))
        assertEquals(deadline,TeraBoxRemoteOriginals.retryDeadline(now,30_000L,false,true,deadline))
        assertEquals(now+120_000L,TeraBoxRemoteOriginals.retryDeadline(now,0L,true,false,null))
        assertEquals(now+120_000L,TeraBoxRemoteOriginals.retryDeadline(now,30_000L,true,true,now+60_000L))
        assertEquals(now+240_000L,TeraBoxRemoteOriginals.retryDeadline(now,240_000L,true,true,now+60_000L))
        assertEquals(0L,TeraBoxRemoteOriginals.retryDeadline(now,0L,false,false,null))
        assertEquals(Long.MAX_VALUE,TeraBoxRemoteOriginals.retryDeadline(Long.MAX_VALUE-1,0L,true,false,null))
    }

    @Test fun olderAcceptedImportIsNotLostBehindTheFirstRecordsPage(){
        val rows=JSONArray()
        repeat(TeraBoxRemoteOriginals.TASK_PAGE_SIZE){i->
            rows.put(JSONObject().put("task_id","new-$i").put("url","https://example.com/new-$i.png")
                .put("upload_to",folder))
        }
        val newer=JSONObject().put("data",JSONObject().put("records",rows))
        assertFalse(TeraBoxRemoteOriginals.matchingTask(newer,"1",url,folder))
        val next=TeraBoxRemoteOriginals.nextTaskPage(1,newer)
        assertEquals(2,next)
        assertTrue(TeraBoxRemoteOriginals.matchingTask(records(),"1",url,folder))
        assertTrue(TeraBoxRemoteOriginals.matchingTask(records(),null,url,folder))
        assertFalse(TeraBoxRemoteOriginals.matchingTask(records(destination="/Other"),"1",url,folder))
        assertEquals(1,TeraBoxRemoteOriginals.nextTaskPage(next,records()))
        assertEquals(next,TeraBoxRemoteOriginals.nextTaskPage(next,JSONObject()))
        assertEquals(1,TeraBoxRemoteOriginals.nextTaskPage(TeraBoxRemoteOriginals.LAST_TASK_PAGE,newer))
        rows.put(JSONObject().put("task_id","oversized"))
        assertEquals(next,TeraBoxRemoteOriginals.nextTaskPage(next,newer))
    }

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
