package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class NduRemoteProofTest {
    private val path="/Nocturne/Books/chapter.epub"
    private val hash="a".repeat(32)

    @Test fun anEmptyPreflightDoesNotSleepButLostWriteEvidenceStillGetsRechecked(){
        val empty=org.json.JSONObject().put("errno",0).put("info",org.json.JSONArray())
        val match=org.json.JSONObject().put("errno",0).put("info",
            org.json.JSONArray().put(org.json.JSONObject().put("path",path)))
        var calls=0
        assertNull(NduRemoteProof.observe(path,false,{error("Unexpected wait")}){calls++;empty})
        assertEquals(1,calls)
        calls=0
        val delays=mutableListOf<Long>()
        val result=NduRemoteProof.observe(path,true,{delays.add(it)}){
            if(++calls<4)empty else match
        }
        assertEquals(path,result?.getString("path"))
        assertEquals(listOf(1200L,2400L,3600L),delays)
        for(settle in listOf(false,true)){
            assertThrows(java.io.IOException::class.java){
                NduRemoteProof.observe(path,settle,{error("Ambiguous observation")}){org.json.JSONObject()}
            }
        }
    }

    @Test fun acceptsExactRemoteReceipt(){
        assertTrue(NduRemoteProof.matches(path,2048,hash,path,2048,128L,hash,true))
    }

    @Test fun rejectsMismatchedDestination(){
        assertFalse(NduRemoteProof.matches(path,2048,hash,
            "/Nocturne/Other/chapter.epub",2048,128L,hash))
    }

    @Test fun rejectsMismatchedSizeAndMissingFileId(){
        assertFalse(NduRemoteProof.matches(path,2048,hash,path,2047,128L,hash))
        assertFalse(NduRemoteProof.matches(path,2048,hash,path,2048,0L,hash))
    }

    @Test fun rejectsWrongHashAndMissingRequiredHash(){
        assertFalse(NduRemoteProof.matches(path,2048,hash,path,2048,128L,
            "b".repeat(32)))
        assertFalse(NduRemoteProof.matches(path,2048,hash,path,2048,128L,
            null,true))
    }

    @Test fun allowsProviderWithoutOptionalHashOnlyWithRemoteIdentity(){
        assertTrue(NduRemoteProof.matches(path,2048,hash,path,2048,128L,null))
    }
    @org.junit.Test fun onlyExactSuccessfulEmptyMetadataProvesAbsence(){
        val path="/folder/original"
        fun response(rows:org.json.JSONArray)=org.json.JSONObject().put("errno",0).put("info",rows)
        org.junit.Assert.assertNull(NduRemoteProof.exactPathRow(response(org.json.JSONArray()),path))
        val row=org.json.JSONObject().put("path",path).put("isdir",0)
        org.junit.Assert.assertEquals(path,NduRemoteProof.exactPathRow(response(org.json.JSONArray().put(row)),path)?.getString("path"))
        val bad=listOf(org.json.JSONObject().put("errno",0),
            response(org.json.JSONArray()).put("errno",-6),
            response(org.json.JSONArray().put(org.json.JSONObject().put("path","/other"))),
            response(org.json.JSONArray().put(row).put(row)),
            response(org.json.JSONArray().put(org.json.JSONObject().put("path",path).put("errno",1))))
        for(value in bad)org.junit.Assert.assertTrue(runCatching{NduRemoteProof.exactPathRow(value,path)}.isFailure)
    }
    @Test fun examinesExactLargeQuotedProviderIdsAndDoesNotCreditFoldersOrMalformedNumbers(){
        fun row(value:Any)=org.json.JSONObject().put("isdir","0")
            .put("fs_id",value).put("size","4096").put("server_mtime","1760000000")
        val first=NduRemoteProof.exactFile(row("9007199254740992"))
        val next=NduRemoteProof.exactFile(row("9007199254740993"))
        assertEquals(9007199254740992L,first.fsId)
        assertEquals(9007199254740993L,next.fsId)
        assertEquals(9007199254740993L,NduRemoteProof.exactFile(row(9007199254740993L)).fsId)
        assertEquals(1760000000L,next.modified)
        assertEquals(0L,NduRemoteProof.exactFile(row("42").apply{remove("server_mtime")}).modified)
        for(value in listOf(row("1e3"),row("9223372036854775808"),row("42").put("isdir",1),
            row("42").put("size",0),row("42").put("server_mtime","malformed")))
            assertTrue(runCatching{NduRemoteProof.exactFile(value)}.isFailure)
    }
}
