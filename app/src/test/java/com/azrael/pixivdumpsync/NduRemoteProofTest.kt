package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class NduRemoteProofTest {
    private val path="/Nocturne/Books/chapter.epub"
    private val hash="a".repeat(32)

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
}
